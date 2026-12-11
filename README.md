# Climate Evidence Explorer

A local retrieval-augmented generation (RAG) research assistant for exploring Germany's annual climate reports from 2018 through 2025. The backend is Java and Spring AI, the frontend is React, and PostgreSQL with pgvector stores the searchable chunks and embeddings.

## What it does

- Extracts text and layout information from the report PDFs and creates page-linked chunks with metadata.
- Searches with both keyword matching and semantic similarity, then combines ranked results.
- Uses Ollama to generate answers grounded in retrieved report evidence, with citations to source pages.
- Shows an inspectable preview of stored chunks and a small sample of their pgvector embeddings.

## Requirements

- Java 17 or newer and Maven
- Node.js and npm
- Docker Desktop with the Docker engine running
- Ollama with the configured chat and embedding models available locally

Pull the default models if they are not already installed:

```powershell
ollama pull qwen3.5:4b
ollama pull qwen3-embedding:0.6b
```

## Add the climate reports

The report PDFs are not included in this repository. Put the eight DWD PDFs for 2018-2025 in `data_pdf/`, using the expected year-based filenames, for example `Klimastatusbericht Deutschland 2025.pdf`.

## Run locally

Start PostgreSQL with the pgvector extension:

```powershell
docker compose up -d
```

Start the Spring Boot backend on port 8080 from IntelliJ, or run:

```powershell
mvn spring-boot:run
```

In a second terminal, start the React frontend:

```powershell
cd frontend
npm install
npm run dev
```

Open the local address printed by Vite. Its `/api` requests are proxied to the backend on port 8080.

The local PostgreSQL connection uses port 5433. `climate-local-dev` is a development-only password; use a different credential for any shared or deployed environment.

## Index reports

After the backend is running and the PDFs are in `data_pdf/`, index all report years:

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/v1/documents/index-all
```

Or index one year:

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/v1/documents/2025/index
```

The indexer stores only chunks currently marked eligible for indexing. The `/search` and `/ask` routes use hybrid retrieval over eligible keyword results and the pgvector results.

## Useful endpoints

- `POST /api/v1/documents/{year}/ask` - answer a question using one report year.
- `GET /api/v1/documents/{year}/search?query=...` - inspect keyword/hybrid search results.
- `GET /api/v1/vector-store/preview?year=2025&limit=6` - inspect stored chunk metadata and the first eight values of each embedding.
- `GET /actuator/health` - check backend health.

The full high-level design is in [docs/Climate_Evidence_Explorer_System_Design.docx](docs/Climate_Evidence_Explorer_System_Design.docx).
