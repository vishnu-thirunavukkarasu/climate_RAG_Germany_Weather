import { useEffect, useState } from 'react';
import { ArrowUp, BookOpen, CloudSun, Database, FileText, GitMerge, Leaf, LoaderCircle, Search, Sparkles } from 'lucide-react';

const YEARS = Array.from({ length: 8 }, (_, index) => 2025 - index);
const SUGGESTIONS = [
  'Which German state had the lowest annual precipitation?',
  'How sunny was Germany compared with the long-term average?',
  'What were the main weather records this year?',
];

export default function App() {
  const [year, setYear] = useState(2025);
  const [question, setQuestion] = useState('');
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const [vectorPreview, setVectorPreview] = useState(null);
  const [vectorError, setVectorError] = useState('');
  const [vectorLoading, setVectorLoading] = useState(false);

  useEffect(() => {
    let cancelled = false;
    async function loadVectorPreview() {
      setVectorLoading(true);
      setVectorError('');
      try {
        const response = await fetch(`/api/v1/vector-store/preview?year=${year}&limit=6`);
        const payload = await response.json();
        if (!response.ok) throw new Error(payload.message || `The backend returned HTTP ${response.status}.`);
        if (!cancelled) setVectorPreview(payload);
      } catch (requestError) {
        if (!cancelled) setVectorError(requestError.message || 'Could not load pgvector rows.');
      } finally {
        if (!cancelled) setVectorLoading(false);
      }
    }
    loadVectorPreview();
    return () => { cancelled = true; };
  }, [year]);

  async function askQuestion(event) {
    event?.preventDefault();
    const trimmedQuestion = question.trim();
    if (!trimmedQuestion || loading) return;

    setLoading(true);
    setError('');
    setResult(null);
    try {
      const response = await fetch(`/api/v1/documents/${year}/ask`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ question: trimmedQuestion, topK: 5 }),
      });
      const responseText = await response.text();
      let payload = {};
      try {
        payload = responseText ? JSON.parse(responseText) : {};
      } catch {
        payload = {};
      }
      if (!response.ok) {
        throw new Error(payload.detail || payload.message || payload.error || `The backend returned HTTP ${response.status}.`);
      }
      setResult(payload);
    } catch (requestError) {
      const isNetworkError = requestError instanceof TypeError;
      setError(isNetworkError
        ? 'Could not reach Spring Boot through the frontend proxy. Confirm the API is running on port 8080, then restart the Vite dev server.'
        : (requestError.message || 'Could not connect to the climate research assistant.'));
    } finally {
      setLoading(false);
    }
  }

  return (
    <main className="page-shell">
      <header className="topbar">
        <a className="brand" href="#top" aria-label="German Weather Records home">
          <span className="brand-icon"><CloudSun size={21} strokeWidth={1.8} /></span>
          <span>FIELDNOTES <i>CLIMATE</i></span>
        </a>
        <div className="period-badge"><span className="status-dot" /> REPORT COLLECTION <b>2018—2025</b></div>
      </header>

      <section className="hero" id="top">
        <div className="eyebrow"><span className="eyebrow-line" /> GERMAN CLIMATE REPORTS <span className="eyebrow-line" /></div>
        <h1>German Weather<br /><em>Records</em></h1>
        <p className="subtitle">A document RAG research assistant for exploring Germany’s annual climate reports, 2018–2025.</p>

        <section className="ask-card" aria-label="Ask a question about climate records">
          <div className="ask-card-top">
            <div className="section-label"><span className="label-icon"><Leaf size={15} /></span> ASK THE REPORTS</div>
            <label className="year-picker">REPORT YEAR
              <select value={year} onChange={(event) => setYear(Number(event.target.value))}>
                {YEARS.map((reportYear) => <option key={reportYear} value={reportYear}>{reportYear}</option>)}
              </select>
            </label>
          </div>
          <form onSubmit={askQuestion}>
            <label className="sr-only" htmlFor="question">Your question</label>
            <textarea
              id="question"
              value={question}
              onChange={(event) => setQuestion(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.shiftKey) {
                  event.preventDefault();
                  askQuestion();
                }
              }}
              placeholder="Ask about temperature, precipitation, sunshine, or weather extremes…"
              rows={3}
              maxLength={1000}
            />
            <div className="ask-card-bottom">
              <span className="input-hint">Answers are grounded in the selected year’s report.</span>
              <button className="submit-button" type="submit" disabled={!question.trim() || loading}>
                {loading ? <><LoaderCircle className="spin" size={16} /> Searching</> : <>Ask question <ArrowUp size={16} /></>}
              </button>
            </div>
          </form>
        </section>

        {!result && !error && <div className="suggestions">
          <span className="suggestion-caption">TRY ASKING</span>
          {SUGGESTIONS.map((suggestion) => (
            <button key={suggestion} onClick={() => setQuestion(suggestion.replace('this year', String(year)))}>{suggestion.replace('this year', String(year))}<span>↗</span></button>
          ))}
        </div>}

        {error && <div className="error-panel" role="alert"><strong>Couldn’t get an answer.</strong><span>{error}</span></div>}

        {result && <section className="answer-card" aria-live="polite">
          <div className="answer-heading"><span className="answer-icon"><BookOpen size={17} /></span><div><span className="section-label">REPORT ANSWER</span><small>{result.year} climate report</small></div></div>
          <p className="answer-text">{result.answer}</p>
          {result.citations?.length > 0 && <div className="sources">
            <div className="sources-title"><FileText size={14} /> SOURCES</div>
            {result.citations.map((citation) => (
              <div className="source-row" key={citation.id}>
                <span className="source-id">{citation.id}</span>
                <span>{citation.sourceFile}<small>Page {citation.startPage}{citation.endPage !== citation.startPage ? `–${citation.endPage}` : ''} · {citation.chunkId}</small></span>
              </div>
            ))}
          </div>}
        </section>}

        <section className="learning-section" aria-labelledby="retrieval-title">
          <div className="section-label"><span className="label-icon"><GitMerge size={15} /></span> UNDER THE HOOD</div>
          <h2 id="retrieval-title">How hybrid search finds evidence</h2>
          <p className="learning-intro">The same question takes two search paths. Each path ranks report chunks in a different way; the system combines those rankings before the answer is written.</p>
          <div className="retrieval-flow">
            <div className="flow-input"><Search size={17} /><strong>Your question</strong><span>for {year}</span></div>
            <div className="flow-branches">
              <article className="retrieval-path keyword-path">
                <div className="path-title"><Search size={15} /><strong>1. Keyword search</strong></div>
                <p>Break the question into words, normalize them, remove common words, and add known English-to-German report terms.</p>
                <p>Score chunks for matching terms and occurrences. A metric guard keeps a temperature question from ranking rainfall-only text.</p>
                <code>“precipitation” → “niederschlag”, “regen”</code>
              </article>
              <article className="retrieval-path vector-path">
                <div className="path-title"><Sparkles size={15} /><strong>2. Semantic search</strong></div>
                <p>Ollama turns the question into a 1,024-number vector. pgvector compares it with stored chunk vectors using cosine distance.</p>
                <p>The year filter limits candidates to the selected report. Similar meaning can match even when the exact words differ.</p>
                <code>question → embedding → nearest chunks</code>
              </article>
            </div>
            <div className="flow-merge"><GitMerge size={16} /><span><strong>3. Merge rankings</strong><small>Reciprocal Rank Fusion rewards chunks that rank well in either list, especially in both.</small></span></div>
            <div className="flow-answer"><BookOpen size={17} /><span><strong>4. Grounded answer</strong><small>The model receives retrieved evidence and returns an answer with page citations.</small></span></div>
          </div>
          <p className="retrieval-note">Only reviewed chunks are embedded. This keeps unverified extraction out of semantic search, while keyword search can still inspect the report’s chunk preview.</p>
        </section>

        <section className="vector-section" aria-labelledby="vector-title">
          <div className="vector-heading">
            <div><div className="section-label"><span className="label-icon"><Database size={15} /></span> LIVE DATABASE VIEW</div><h2 id="vector-title">Chunks stored in pgvector</h2></div>
            {vectorPreview && <div className="vector-stats"><strong>{vectorPreview.totalVectors}</strong> vectors <span>·</span> <strong>{vectorPreview.reportYears}</strong> years <span>·</span> <strong>{vectorPreview.maxDimensions}</strong> dimensions each</div>}
          </div>
          <p className="learning-intro">Each row is an approved text chunk plus its metadata and embedding. The values below are the first 8 of 1,024 stored numbers; search uses all 1,024.</p>
          {vectorLoading && <p className="vector-status" aria-live="polite">Loading the {year} rows from PostgreSQL…</p>}
          {vectorError && <div className="vector-error" role="alert">Could not load the vector preview: {vectorError}</div>}
          {!vectorLoading && !vectorError && vectorPreview?.samples?.length === 0 && <p className="vector-status">No indexed chunks for {year} yet. Index that year, then reopen or change the year selector.</p>}
          {!vectorLoading && vectorPreview?.samples?.length > 0 && <div className="vector-list">
            {vectorPreview.samples.map((sample) => <article className="vector-row" key={sample.chunkId}>
              <div className="vector-row-top"><strong>{sample.chunkId}</strong><span>{sample.sourceFile} · page {sample.startPage}{sample.endPage !== sample.startPage ? `–${sample.endPage}` : ''}</span></div>
              <p>{sample.contentExcerpt}{sample.contentExcerpt?.length >= 260 ? '…' : ''}</p>
              <div className="vector-values"><span className="vector-dimension">{sample.dimensions}D</span><code>{sample.firstEightValues}</code></div>
            </article>)}
          </div>}
          <p className="embedding-explainer"><strong>How to read these numbers:</strong> the embedding is a numeric fingerprint of the chunk’s meaning. Individual values do not correspond to words you can read. pgvector compares the whole fingerprint with the question’s fingerprint to find nearby meanings.</p>
        </section>
      </section>

      <footer className="footer"><span>CLIMATE EVIDENCE EXPLORER</span><span>GERMANY · 2018—2025</span></footer>
    </main>
  );
}
