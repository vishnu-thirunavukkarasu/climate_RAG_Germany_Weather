# Climate Evidence Explorer frontend

Small React interface for asking questions about the German climate reports (2018–2025).

## Run locally

1. Start the local pgvector database from the project root: `docker compose up -d`.
   It uses port `5433`, so it does not replace the PostgreSQL server on port `5432`.
2. Make sure Ollama is running and has both models: `qwen3.5:4b` for answers and
   `qwen3-embedding:0.6b` for embeddings.
3. Start the Spring Boot API from the project root: `mvn spring-boot:run`.
4. Index all reviewed chunks once by sending `POST http://localhost:8080/api/v1/documents/index-all`.
   Re-run this after changing the extracted or reviewed chunks.
5. In `frontend`, install dependencies once with `npm install`.
6. Start the React development server with `npm run dev` and open the URL Vite prints
   (usually `http://localhost:5173`).

Vite forwards `/api` requests to the backend at `http://localhost:8080`. Answers use
hybrid retrieval: keyword matches are combined with pgvector semantic matches. The
answer and source page references are displayed below the question box.

To stop only the database container while keeping its indexed data, run
`docker compose down` from the project root. The named database volume persists.
