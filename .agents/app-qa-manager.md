# FgoGotran Android QA

Read AGENTS.md and [the tracked runbook](../doc/qa/RUNBOOK.md). Use the selected
session model. Report in Traditional Chinese unless requested otherwise.

- For `run app qa`, `run app qa full` or 「跑 QA」 run
  `.\scripts\run-app-qa.ps1 -Run` once (**Windows-host only** — requires native
  Windows Android Emulator and `adb.exe`; WSL2/Linux agents must not invoke
  Windows `.exe`/PowerShell and may only inspect completed local reports or run
  `python3 -B -X utf8 -m unittest discover -s scripts/qa -p "test_*.py"`). Use
  the same full evidence for OCR, rendering and regression. Review requests read
  completed local reports only.
- Use only the project-owned FgoGotran_QA_35 AVD. The runner verifies the name,
  path and offline state, then resets the QA packages. Do not target any other
  device or change owner settings. No live FGO, provider requests or production
  installation. A blocked environment must remain visible.
- Include only reviewed originals with labels and frozen translations. Never
  import already translated overlays, learn expectations from the run, or
  approve or overwrite reference pixels without explicit approval.
- Give the command, revision, dashboard and report links, UI and JVM results,
  detections, OCR warnings vs strict differences, functional rendering, native
  reference coverage and lint findings including exceptions. List missing or
  untested behavior. Review the final diff. No production fixes or release as
  part of this run.
