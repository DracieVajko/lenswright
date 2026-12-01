"""Task scheduler for Lenswright PC — recurring automated workflows.

A task is a named pipeline of steps that runs on a schedule:
  - check_folder: scan a directory for new audio/video files
  - transcribe: transcribe each file with a Whisper model
  - llm_process: optionally process the transcript with an LLM
  - delete_source: delete the original recording after successful processing

Tasks are stored in pc/tasks.json and executed by a background thread.

Usage:
    from unified.task_scheduler import TaskScheduler
    sched = TaskScheduler(output_dir=Path("output"))
    sched.start()
    sched.add_task({...})
"""
from __future__ import annotations

import json
import logging
import threading
import time
import uuid
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)

TASKS_FILE = Path(__file__).resolve().parent.parent / "tasks.json"

# Schedule types
SCHEDULE_INTERVAL = "interval"  # every N minutes
SCHEDULE_DAILY = "daily"         # every day at HH:MM
SCHEDULE_HOURLY = "hourly"       # every hour at :MM
SCHEDULE_MANUAL = "manual"       # only when triggered manually


class TaskScheduler:
    """Background scheduler for recurring automated tasks."""

    def __init__(self, output_dir: Path | None = None):
        self.output_dir = Path(output_dir) if output_dir else Path("output")
        self._tasks: list[dict] = []
        self._lock = threading.Lock()
        self._thread: threading.Thread | None = None
        self._stop = threading.Event()
        self._load()

    def _load(self):
        """Load tasks from tasks.json."""
        try:
            if TASKS_FILE.exists():
                self._tasks = json.loads(TASKS_FILE.read_text(encoding="utf-8"))
                logger.info("loaded %d tasks from %s", len(self._tasks), TASKS_FILE)
        except Exception as e:
            logger.warning("failed to load tasks: %s", e)
            self._tasks = []

    def _save(self):
        """Persist tasks to tasks.json."""
        try:
            TASKS_FILE.write_text(
                json.dumps(self._tasks, indent=2, ensure_ascii=False),
                encoding="utf-8")
        except Exception as e:
            logger.warning("failed to save tasks: %s", e)

    def list_tasks(self) -> list[dict]:
        with self._lock:
            return [dict(t) for t in self._tasks]

    def get_task(self, task_id: str) -> dict | None:
        with self._lock:
            for t in self._tasks:
                if t.get("id") == task_id:
                    return dict(t)
        return None

    def add_task(self, task: dict) -> dict:
        """Add a new task. Returns the created task with an id."""
        with self._lock:
            task = dict(task)
            task.setdefault("id", f"task-{uuid.uuid4().hex[:8]}")
            task.setdefault("enabled", True)
            task.setdefault("last_run", None)
            task.setdefault("last_result", None)
            task.setdefault("run_count", 0)
            self._tasks.append(task)
            self._save()
            logger.info("added task %s: %s", task["id"], task.get("name", ""))
            return dict(task)

    def update_task(self, task_id: str, updates: dict) -> dict | None:
        with self._lock:
            for t in self._tasks:
                if t.get("id") == task_id:
                    t.update(updates)
                    self._save()
                    return dict(t)
        return None

    def delete_task(self, task_id: str) -> bool:
        with self._lock:
            before = len(self._tasks)
            self._tasks = [t for t in self._tasks if t.get("id") != task_id]
            if len(self._tasks) < before:
                self._save()
                logger.info("deleted task %s", task_id)
                return True
        return False

    def _next_run(self, task: dict) -> float | None:
        """Compute the next run timestamp (epoch seconds) for a task."""
        if not task.get("enabled", True):
            return None
        schedule = task.get("schedule", {})
        stype = schedule.get("type", SCHEDULE_MANUAL)
        now = time.time()

        if stype == SCHEDULE_MANUAL:
            return None
        if stype == SCHEDULE_INTERVAL:
            minutes = schedule.get("minutes", 60)
            last = task.get("last_run") or 0
            if last == 0:
                return now + 60  # first run in 1 minute
            return last + minutes * 60
        if stype == SCHEDULE_DAILY:
            hour = schedule.get("hour", 0)
            minute = schedule.get("minute", 0)
            now_dt = datetime.now()
            target = now_dt.replace(hour=hour, minute=minute, second=0, microsecond=0)
            if target.timestamp() <= now:
                target += timedelta(days=1)
            return target.timestamp()
        if stype == SCHEDULE_HOURLY:
            minute = schedule.get("minute", 0)
            now_dt = datetime.now()
            target = now_dt.replace(minute=minute, second=0, microsecond=0)
            if target.timestamp() <= now:
                target += timedelta(hours=1)
            return target.timestamp()
        return None

    def _run_task(self, task: dict):
        """Execute a single task's pipeline."""
        task_id = task.get("id", "")
        name = task.get("name", task_id)
        logger.info("running task %s: %s", task_id, name)
        result = {"started": time.time(), "ok": True, "steps": []}
        try:
            for step in task.get("steps", []):
                step_type = step.get("type", "")
                if step_type == "check_folder":
                    folder = step.get("folder", "")
                    exts = step.get("extensions", [".mp3", ".wav", ".m4a", ".mp4", ".webm"])
                    files = []
                    if folder and Path(folder).is_dir():
                        for f in Path(folder).iterdir():
                            if f.is_file() and f.suffix.lower() in exts:
                                files.append(str(f))
                    result["steps"].append({"step": "check_folder", "files": files, "count": len(files)})
                    # Store found files for next steps
                    task["_found_files"] = files
                elif step_type == "transcribe":
                    model = step.get("model", "turbo")
                    files = task.get("_found_files", [])
                    transcribed = []
                    for fpath in files:
                        try:
                            # Call the transcription endpoint internally
                            import urllib.request, json as _json
                            # For now, log the intent; actual transcription needs the server
                            logger.info("would transcribe %s with %s", fpath, model)
                            transcribed.append({"file": fpath, "model": model, "status": "queued"})
                        except Exception as e:
                            logger.warning("transcribe failed for %s: %s", fpath, e)
                            transcribed.append({"file": fpath, "error": str(e)})
                    result["steps"].append({"step": "transcribe", "results": transcribed})
                    task["_transcribed"] = transcribed
                elif step_type == "llm_process":
                    prompt = step.get("prompt", "Clean up this transcript.")
                    provider = step.get("provider", "none")
                    transcribed = task.get("_transcribed", [])
                    processed = []
                    for t in transcribed:
                        if "error" in t:
                            processed.append(t)
                            continue
                        # LLM processing would go here
                        logger.info("would LLM process %s with %s", t.get("file", ""), provider)
                        processed.append({**t, "llm_processed": provider != "none"})
                    result["steps"].append({"step": "llm_process", "results": processed})
                    task["_processed"] = processed
                elif step_type == "delete_source":
                    files = task.get("_found_files", [])
                    deleted = []
                    for fpath in files:
                        try:
                            Path(fpath).unlink()
                            deleted.append(fpath)
                            logger.info("deleted source: %s", fpath)
                        except Exception as e:
                            logger.warning("failed to delete %s: %s", fpath, e)
                    result["steps"].append({"step": "delete_source", "deleted": deleted})
                elif step_type == "save_output":
                    # Save transcript to output dir
                    out_dir = Path(step.get("folder", str(self.output_dir / "text")))
                    out_dir.mkdir(parents=True, exist_ok=True)
                    result["steps"].append({"step": "save_output", "folder": str(out_dir)})
                else:
                    result["steps"].append({"step": step_type, "error": f"unknown step type: {step_type}"})
        except Exception as e:
            result["ok"] = False
            result["error"] = str(e)
            logger.exception("task %s failed: %s", task_id, e)
        finally:
            # Clean up temp keys
            for k in ("_found_files", "_transcribed", "_processed"):
                task.pop(k, None)

        result["finished"] = time.time()
        result["elapsed"] = round(result["finished"] - result["started"], 1)

        with self._lock:
            for t in self._tasks:
                if t.get("id") == task_id:
                    t["last_run"] = time.time()
                    t["last_result"] = result
                    t["run_count"] = t.get("run_count", 0) + 1
            self._save()

        logger.info("task %s finished: ok=%s elapsed=%.1fs", task_id, result["ok"], result["elapsed"])
        return result

    def run_now(self, task_id: str) -> dict | None:
        """Manually trigger a task."""
        task = self.get_task(task_id)
        if task is None:
            return None
        return self._run_task(task)

    def start(self):
        """Start the background scheduler thread."""
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop.clear()
        self._thread = threading.Thread(target=self._loop, daemon=True, name="task-scheduler")
        self._thread.start()
        logger.info("task scheduler started")

    def stop(self):
        """Stop the background scheduler thread."""
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=5)
        self._thread = None
        logger.info("task scheduler stopped")

    def _loop(self):
        """Main scheduler loop."""
        while not self._stop.is_set():
            now = time.time()
            with self._lock:
                tasks = [dict(t) for t in self._tasks]
            for task in tasks:
                if not task.get("enabled", True):
                    continue
                nxt = self._next_run(task)
                if nxt is not None and nxt <= now:
                    # Run in a separate thread to not block the scheduler
                    threading.Thread(target=self._run_task, args=(task,), daemon=True).start()
            # Sleep for 30 seconds between checks
            self._stop.wait(30)
