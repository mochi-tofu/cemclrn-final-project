"""
Tier 2 server for the waste segregation system (FastAPI).

Jobs:
  1. Ingest photos uploaded by the Android app (POST /upload).
  2. Export uploads for retraining in Colab (GET /uploads/export).
  3. Store model versions and serve the newest one to phones
     (POST /model, GET /model/latest, GET /model/{version}).

Run:  API_KEY=some-secret uvicorn main:app --host 0.0.0.0 --port 8000
Docs: open http://localhost:8000/docs in a browser (you can test every endpoint there).
"""

import csv
import hashlib
import io
import json
import os
import re
import sqlite3
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import FileResponse, StreamingResponse

# ---------- Settings ----------

SERVER_DIR = Path(__file__).resolve().parent
DATA_DIR = Path(os.environ.get("DATA_DIR", SERVER_DIR / "data"))
UPLOAD_DIR = DATA_DIR / "uploads"
MODEL_DIR = DATA_DIR / "models"
DB_PATH = DATA_DIR / "uploads.db"
LABELS_PATH = Path(os.environ.get("LABELS_PATH", SERVER_DIR.parent / "labels.txt"))
API_KEY = os.environ.get("API_KEY", "")

MAX_IMAGE_BYTES = 10 * 1024 * 1024   # 10 MB
MAX_MODEL_BYTES = 100 * 1024 * 1024  # 100 MB
VERSION_RE = re.compile(r"^v\d+$")   # v1, v2, ...

for d in (UPLOAD_DIR, MODEL_DIR):
    d.mkdir(parents=True, exist_ok=True)

LABELS = [l.strip() for l in LABELS_PATH.read_text().splitlines() if l.strip()]

# ---------- Database (one row per uploaded photo) ----------


def db():
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    return conn


with db() as conn:
    conn.execute(
        """CREATE TABLE IF NOT EXISTS uploads (
            id TEXT PRIMARY KEY,
            path TEXT NOT NULL,
            user_label TEXT NOT NULL,
            predicted_label TEXT NOT NULL,
            confidence REAL NOT NULL,
            model_version TEXT NOT NULL,
            client_timestamp TEXT NOT NULL,
            received_at TEXT NOT NULL,
            size_bytes INTEGER NOT NULL,
            exported INTEGER NOT NULL DEFAULT 0
        )"""
    )

app = FastAPI(title="Waste segregation Tier 2 server")


def require_key(x_api_key: Optional[str]):
    """Team-only endpoints need the X-API-Key header to match the API_KEY setting."""
    if not API_KEY:
        raise HTTPException(500, "Server has no API_KEY set. Restart it with API_KEY=...")
    if x_api_key != API_KEY:
        raise HTTPException(401, "Wrong or missing X-API-Key header")


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def version_number(v: str) -> int:
    return int(v[1:])


# ---------- Status ----------


@app.get("/")
def status():
    """Quick check that the server is up, with upload counts per label (handy for the demo)."""
    with db() as conn:
        rows = conn.execute(
            "SELECT user_label, COUNT(*) AS n, SUM(exported = 0) AS new FROM uploads GROUP BY user_label"
        ).fetchall()
    latest = latest_version()
    return {
        "status": "ok",
        "labels": LABELS,
        "uploads": {r["user_label"]: {"total": r["n"], "not_exported": r["new"]} for r in rows},
        "latest_model": latest,
    }


# ---------- 1. Ingest uploads from the phone ----------


@app.post("/upload")
async def upload(
    image: UploadFile = File(...),
    predicted_label: str = Form(...),
    confidence: float = Form(...),
    user_label: str = Form(...),
    model_version: str = Form(...),
    timestamp: str = Form(...),
):
    if user_label not in LABELS or predicted_label not in LABELS:
        raise HTTPException(400, f"Labels must be one of {LABELS}")
    if not 0.0 <= confidence <= 1.0:
        raise HTTPException(400, "confidence must be between 0 and 1")

    data = await image.read()
    if len(data) > MAX_IMAGE_BYTES:
        raise HTTPException(413, "Image too large")
    if not data.startswith(b"\xff\xd8"):
        raise HTTPException(400, "Image must be a JPEG")

    # The file name is made here, never taken from the client (no path tricks).
    upload_id = uuid.uuid4().hex
    folder = UPLOAD_DIR / user_label
    folder.mkdir(exist_ok=True)
    path = folder / f"{upload_id}.jpg"
    path.write_bytes(data)

    with db() as conn:
        conn.execute(
            "INSERT INTO uploads VALUES (?,?,?,?,?,?,?,?,?,0)",
            (upload_id, str(path.relative_to(DATA_DIR)), user_label, predicted_label, confidence,
             model_version, timestamp, now_iso(), len(data)),
        )
    return {"ok": True, "id": upload_id}


# ---------- 2. Export uploads for Colab ----------


@app.get("/uploads/export")
def export_uploads(only_new: bool = True, mark_exported: bool = True, x_api_key: Optional[str] = Header(None)):
    """
    Zip of uploaded photos plus manifest.csv, for retraining in Colab.
    only_new=true: only photos not exported before. mark_exported=true: mark them as exported.
    Team only (X-API-Key), because the photos are user data.
    """
    require_key(x_api_key)
    with db() as conn:
        query = "SELECT * FROM uploads" + (" WHERE exported = 0" if only_new else "") + " ORDER BY received_at"
        rows = conn.execute(query).fetchall()

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        manifest = io.StringIO()
        w = csv.writer(manifest)
        w.writerow(["file", "user_label", "predicted_label", "confidence", "model_version",
                    "client_timestamp", "received_at"])
        for r in rows:
            src = DATA_DIR / r["path"]
            if not src.exists():
                continue
            arc = f"{r['user_label']}/{r['id']}.jpg"
            z.write(src, arc)
            w.writerow([arc, r["user_label"], r["predicted_label"], r["confidence"], r["model_version"],
                        r["client_timestamp"], r["received_at"]])
        z.writestr("manifest.csv", manifest.getvalue())

    if mark_exported and rows:
        with db() as conn:
            conn.executemany("UPDATE uploads SET exported = 1 WHERE id = ?", [(r["id"],) for r in rows])

    name = f"uploads_{datetime.now().strftime('%Y%m%d_%H%M%S')}.zip"
    return StreamingResponse(
        io.BytesIO(buf.getvalue()),
        media_type="application/zip",
        headers={"Content-Disposition": f'attachment; filename="{name}"', "X-Upload-Count": str(len(rows))},
    )


# ---------- 3. Model registry ----------


def model_paths(version: str):
    return MODEL_DIR / f"model_{version}.tflite", MODEL_DIR / f"model_{version}.json"


def latest_version() -> Optional[str]:
    versions = [p.stem.replace("model_", "") for p in MODEL_DIR.glob("model_v*.tflite")]
    versions = [v for v in versions if VERSION_RE.match(v)]
    return max(versions, key=version_number) if versions else None


@app.post("/model")
async def register_model(
    version: str = Form(...),
    model: UploadFile = File(...),
    metadata: Optional[UploadFile] = File(None),
    x_api_key: Optional[str] = Header(None),
):
    """Team uploads a new .tflite (and optionally its model_vN.json). Team only (X-API-Key)."""
    require_key(x_api_key)
    if not VERSION_RE.match(version):
        raise HTTPException(400, "version must look like v1, v2, ...")
    tflite_path, json_path = model_paths(version)
    if tflite_path.exists():
        raise HTTPException(409, f"{version} already exists. Use a new version number.")

    data = await model.read()
    if len(data) > MAX_MODEL_BYTES:
        raise HTTPException(413, "Model too large")
    if data[4:8] != b"TFL3":
        raise HTTPException(400, "File is not a .tflite model")
    sha = hashlib.sha256(data).hexdigest()

    meta = {}
    if metadata is not None:
        try:
            meta = json.loads(await metadata.read())
        except json.JSONDecodeError:
            raise HTTPException(400, "metadata must be a JSON file")
        # Chai's model_vN.json lists the hash of the shipped variant: it must match the uploaded file.
        if meta.get("sha256") and meta["sha256"].lower() != sha:
            raise HTTPException(400, "SHA-256 in metadata does not match the uploaded .tflite file")

    tflite_path.write_bytes(data)
    meta.update({"version": version, "sha256": sha, "size_bytes": len(data), "registered_at": now_iso()})
    json_path.write_text(json.dumps(meta, indent=2))
    return {"ok": True, "version": version, "sha256": sha, "latest": latest_version()}


@app.get("/model/latest")
def model_latest():
    """What the app calls on start: {version, url, sha256}."""
    v = latest_version()
    if v is None:
        raise HTTPException(404, "No model registered yet")
    _, json_path = model_paths(v)
    meta = json.loads(json_path.read_text())
    return {"version": v, "url": f"/model/{v}", "sha256": meta["sha256"],
            "test_accuracy": meta.get("testAccuracy"), "date": meta.get("date")}


@app.get("/model/{version}")
def model_download(version: str):
    """Download one model version (also used for rollback)."""
    if not VERSION_RE.match(version):
        raise HTTPException(400, "version must look like v1, v2, ...")
    tflite_path, _ = model_paths(version)
    if not tflite_path.exists():
        raise HTTPException(404, f"No model {version}")
    return FileResponse(tflite_path, media_type="application/octet-stream", filename=tflite_path.name)


@app.get("/model/{version}/meta")
def model_meta(version: str):
    if not VERSION_RE.match(version):
        raise HTTPException(400, "version must look like v1, v2, ...")
    _, json_path = model_paths(version)
    if not json_path.exists():
        raise HTTPException(404, f"No model {version}")
    return json.loads(json_path.read_text())
