# 14. Ledger Explorer: a demo UI served by Spring Boot

- Status: Accepted
- Date: 2026-11-30

## Context

The API is the product; Swagger already documents it. A small UI makes the interesting behaviour
visible in a demo: an idempotent retry shown as "Replayed", a 409 on key reuse, a 422 on
insufficient funds, a reconciliation result. CLAUDE.md requires that the UI contains no business
logic.

## Decision

- **React + Vite** in `ui/`, plain JavaScript, no state library, no router: four panels (create
  account, account + balance, transfer, reconciliation) and an activity log.
- **No business logic in the UI.** It sends what the user typed (amounts in minor units, no
  conversion) and shows the API's answer verbatim, including problem details. It generates an
  `Idempotency-Key` per form and lets the user keep it to demonstrate replays.
- **Served by the same jar.** `frontend-maven-plugin` downloads a pinned Node, runs `npm ci` and
  `npm run build`; Vite writes into `target/classes/static`. One artifact, one origin (no CORS),
  and the Docker image and Cloud Run deploy need no change beyond copying `ui/`.
- `npm run dev` in `ui/` gives hot reload and proxies API calls to `localhost:8080`.

Alternative: a separate frontend deployment (e.g. static hosting + CDN). Better for a real product
with its own release cycle; overkill for a demo of a backend project.

## Consequences

- Every Maven build also builds the UI (a few seconds after the first Node download). Skip with
  `-Dskip.installnodenpm -Dskip.npm` for backend-only work.
- No UI tests beyond "the page is served" (`LedgerExplorerUiIT`); the logic it would test lives in
  the backend, which is tested.
