# Case Intake & Extraction Review

Clinical safety case extraction and human review prototype built with Spring Boot and Angular.

## Provider & Model
* **LLM Provider:** Google Gemini (`com.google.genai` client)
* **Default Model:** `gemini-3.8-flash` (configurable via `GEMINI_MODEL`)

## Running Without an API Key (Current Review Mode)
By default, Gemini batch extraction is skipped at startup (`RUN_EXTRACTION` is not set to `true`), so the backend serves existing files from `Doc/` and `extraction json/` immediately.

cd /Users/raman/Downloads/caseintake/case-reviewer
ng serve


### `NOTES.md`

```markdown
# Engineering Notes

## What Built:
* **Gated Batch Extraction (`Application.java`):** Added a `RUN_EXTRACTION=true` guard around the `CommandLineRunner` extraction flow so local API and UI work does not trigger slow or rate-limited Gemini calls on startup. Included retry backoff for transient API errors (`429`, `503`, `5xx`) and provenance span normalization against source text.
* **REST API & Persistence (`ReviewController.java`):** Implemented endpoints under `/api/cases` (`GET /api/cases`, `GET /api/cases/{docId}`, and `POST /api/cases/{docId}`) reading from `Doc/` and `extraction json/`. Switched serialization from `JsonNode` to standard Java `Object`/`Map` structures so JSON fields serialize cleanly without exposing `JsonNode` getter properties.
* **Reviewer UI (`case-reviewer`):** Built an Angular standalone UI using `provideHttpClient()` and `HttpClient` to list documents, display the source document and extracted fields side by side, highlight quote spans (`start`..`end`), edit values, and save updates via `POST`.

## Checker Output on the Four Labeled Documents
Paste the exact output of `tools/check.py` here once run:
