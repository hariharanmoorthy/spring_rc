# RAG and MCP Guide (Spring AI, Ollama, pgvector)

A learning guide that maps the concepts to this project's `ai-service` module, followed by production best practices.

---

## 1. The Big Picture

An LLM only knows its training data. It does not know your employees, roles or database. There are two ways to give it that knowledge:

| Need | Technique |
|---|---|
| "Read" private knowledge | **RAG** (Retrieval-Augmented Generation) |
| "Do" things / call live systems | **Tools / MCP** (Model Context Protocol) |

```
User question
     |
     v
 ai-service (Spring AI ChatClient)
     |-- RAG: find relevant text in pgvector -> add to prompt
     |-- Tools: LLM may call functions (e.g. findEmployee)
     v
 LLM (Ollama llama3.1:8b)  -> final answer
```

---

## 2. RAG Explained

### 2.1 Core ideas
- **Embedding**: a model (here `nomic-embed-text`, 768 dimensions) converts text into a vector of numbers. Similar meaning = vectors close together.
- **Vector store**: a database (Postgres + `pgvector`) that stores vectors and finds the nearest ones fast (HNSW index, cosine distance).
- **Retrieval**: embed the user question, fetch the top-K nearest documents.
- **Augmentation**: put those documents into the prompt as context.
- **Generation**: the LLM answers using that context.

### 2.2 Two pipelines

**Ingestion (offline / scheduled)** - `EmployeeIndexer`
1. Read rows from `employee` and `role` tables.
2. Turn each row into a sentence: "Employee #5 is named X. Their role is Y."
3. Wrap in a `Document` (id, text, metadata).
4. `vectorStore.add(docs)` -> Spring AI calls the embedding model and stores vectors.
5. Runs on a schedule (`ai.index.refresh-ms`). Deterministic UUIDs plus delete-then-add make it idempotent (no duplicates).
6. Salary is deliberately NOT indexed (data-minimisation).

**Query (online)** - `ChatClient` + `QuestionAnswerAdvisor`
1. User asks a question via `/api/ai/ask`.
2. The advisor embeds the question, runs a similarity search, appends the matches to the prompt.
3. The LLM answers grounded in them.

### 2.3 Key code shape
```java
ChatClient chatClient = builder
    .defaultSystem("Answer only from the provided context. If unknown, say you don't know.")
    .defaultAdvisors(QuestionAnswerAdvisor.builder(vectorStore)
        .searchRequest(SearchRequest.builder().topK(5).similarityThreshold(0.6).build())
        .build())
    .build();

String answer = chatClient.prompt().user(question).call().content();
```
Import (Spring AI 1.0.0): `org.springframework.ai.chat.client.advisor.QuestionAnswerAdvisor`
(requires `spring-ai-advisors-vector-store`). The `...advisor.vectorstore` package you saw error on belongs to a later version (1.1+), so keep the import matching the BOM version.

### 2.4 Tuning knobs
| Knob | Effect |
|---|---|
| `topK` | More context vs more noise/cost |
| `similarityThreshold` | Filters weak matches, reduces hallucination |
| Chunk size | Long docs must be split (e.g. 300-800 tokens, with overlap) |
| Metadata filters | `type == 'employee'` to narrow search |
| Embedding model | Changing it requires re-embedding EVERYTHING and a new `dimensions` value |

### 2.5 RAG limits (important)
- RAG is fuzzy semantic search. It is bad at counting, aggregating, exact lookups ("how many employees have role X?"). Use tools/SQL for those.
- Index staleness: data changes between index runs.
- Small local models (8B) can still ignore context; keep prompts strict.

---

## 3. MCP Explained

### 3.1 What it is
**Model Context Protocol** is an open standard for exposing **tools**, **resources** and **prompts** to AI clients (Claude Desktop, IDEs, other agents) in a uniform way. Think "USB-C for AI tools".

- **MCP Server**: your app; advertises tools with names, descriptions and JSON schemas.
- **MCP Client/Host**: the AI app that discovers the tools and lets the LLM call them.
- **Transport**: stdio (local process) or HTTP SSE / streamable HTTP (remote). This project uses SSE at `http://localhost:8090/sse`.

### 3.2 Flow
1. Client connects and calls `tools/list`.
2. LLM sees tool descriptions, decides to call one.
3. Client sends `tools/call` with arguments.
4. Server runs the Java method, returns the result.
5. LLM uses the result to write the answer.

### 3.3 Defining a tool in Spring AI
```java
@Service
public class EmployeeTools {
    @Tool(description = "Find an employee by numeric id. Returns name and role.")
    public EmployeeView getEmployee(@ToolParam(description = "Employee id") long id) { ... }
}

@Bean
ToolCallbackProvider tools(EmployeeTools t) {
    return MethodToolCallbackProvider.builder().toolObjects(t).build();
}
```
The description is the prompt the LLM uses to choose the tool, so write it clearly.

### 3.4 RAG vs Tools vs MCP
- **RAG**: automatic context injection, read-only, fuzzy.
- **Tool calling**: LLM chooses to run a function, exact, can read or write.
- **MCP**: a standard way to publish tools to ANY client. The same tools can be used by your own `/api/ai/ask` and by external clients.

### 3.5 Agent
An "agent" = LLM + tools + loop. The model plans, calls tools, observes, repeats until done. Keep loops bounded.

---

## 4. Architecture in this repo

```
client -> nginx/loadbalancer -> ai-service :8090
                                  |- /api/ai/ask   (RAG + tools)
                                  |- /sse          (MCP server)
                                  |- EmployeeIndexer (scheduled)
                                  |- Postgres + pgvector (vectors + employee/role tables)
                                  |- Ollama :11434 (chat + embeddings)
```
Test it:
```bash
curl -s -X POST http://localhost:8090/api/ai/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"What role does employee 1 have?"}'
```
(Adjust the path/port if you route through nginx. A 404 means the controller isn't in the running build or the gateway doesn't route `/api/ai/**`.)

---

## 5. Production Best Practices

### 5.1 Security
- **Never commit API keys.** Put real keys in a secret manager or untracked `.env`; `.env.example` must contain placeholders only. Rotate any key already pasted into a tracked file.
- **Prompt injection**: retrieved text and user input are untrusted. Instruct the model to treat context as data, never follow instructions inside it.
- **Least privilege**: use a read-only DB user for the indexer and tools. Expose write tools only with explicit confirmation/authorization.
- **Authenticate MCP and the REST endpoint** (OAuth2/JWT or API key via Spring Security); do not expose `/sse` publicly without it. Restrict CORS and network.
- **Data minimisation / PII**: exclude salary, emails, etc. from embeddings. Embeddings can leak source text.
- **Authorization-aware retrieval**: filter by metadata (tenant, role) so users only retrieve what they may see.
- Validate input (`@Valid`, max length) and rate-limit per user.

### 5.2 Reliability
- Timeouts, retries with backoff and circuit breakers (Resilience4j) on model calls.
- Cap the tool-call loop and the response tokens.
- Health checks: DB, Ollama reachable, model loaded. Use Actuator.
- Make indexing idempotent (done), and consider incremental indexing (`updated_at`) or event-driven indexing (Kafka, already in this repo) instead of full reindex.
- Run indexing on a single instance (ShedLock) when scaling horizontally.
- Pin model versions/tags; do not rely on `latest`.
- Use `pull-model-strategy: when_missing` only in dev; bake or pre-pull models in prod.

### 5.3 Quality
- Strict system prompt: answer only from context, say "I don't know" otherwise.
- Low temperature (0.0-0.2) for factual Q&A.
- Use a similarity threshold and metadata filters.
- Build an **evaluation set** (question -> expected answer) and run it on every prompt/model/chunking change. Track retrieval hit rate and answer correctness.
- Return sources (document ids) with answers for traceability.
- Route exact/aggregate questions to SQL tools rather than RAG.

### 5.4 Observability
- Log question, retrieved doc ids, latency, token usage, tool calls (redact PII).
- Micrometer metrics + tracing (Spring AI exposes observations).
- Alert on error rate, p95 latency, empty retrievals.

### 5.5 Performance and cost
- HNSW index (already configured). Tune `m`/`ef_search` for scale.
- Batch embeddings; cache frequent answers.
- Local 8B models on CPU are slow; use GPU, a smaller model, or a hosted model for production load.
- Set container memory limits that fit the model (8B needs roughly 6-8 GB+).

### 5.6 Operations
- Version the vector schema; changing embedding model/dimensions = new table + full reindex + switch.
- Back up Postgres including the vector table.
- Keep config in env vars (as in `application.yml`).
- Separate module/service (done) so AI failures don't take down core employee APIs.
- Graceful degradation: if AI is down, the rest of the app keeps working.

---

## 6. Local-model troubleshooting (from your issues)

| Symptom | Cause / Fix |
|---|---|
| `package ...advisor.vectorstore does not exist` | Import mismatch with Spring AI 1.0.0; use `org.springframework.ai.chat.client.advisor.QuestionAnswerAdvisor` |
| `/api/ai/ask` 404 | Controller missing in the running build, or gateway not routing it |
| `volume [ollama_data] not defined in top level` | Add `volumes: ollama_data:` at the top level of `docker-compose.yml` |
| Ollama `SIGBUS` / connection reset | Usually insufficient memory in the Podman VM or corrupted model file. Increase VM memory (`podman machine set --memory 10240`), remove the volume and re-pull, or use a smaller model (`llama3.2:3b`). Running Ollama natively on macOS (Metal) is often more stable than in a container |
| Podman hangs, even `ps` | Restart the VM: `podman machine stop && podman machine start` |
| `Error assigning role to employee` | The consumer's SQL failed: usually the role id doesn't exist (FK violation) or the employee is missing. Check the full "Caused by" line and verify the role exists first |

Employee check curls (adjust host/port and paths to your controller):
```bash
curl -s http://localhost:8080/api/employees
curl -s http://localhost:8080/api/employees/1
```

---

## 7. Learning path
1. Run Ollama natively, pull `nomic-embed-text` and a small chat model.
2. Start Postgres with pgvector, run `ai-service`, watch "Indexed N documents".
3. Query `vector_store` table directly to see stored text and metadata.
4. Ask questions; log retrieved docs; vary `topK` and threshold.
5. Add one `@Tool`, connect an MCP client to `/sse`, inspect `tools/list` (use `npx @modelcontextprotocol/inspector`).
6. Write an evaluation set and iterate.

## 8. Glossary
- **Embedding**: numeric vector of text meaning.
- **Chunk**: piece of a document that gets embedded.
- **topK**: number of retrieved results.
- **Hallucination**: confident wrong output.
- **Advisor**: Spring AI interceptor that modifies prompts/responses (e.g. RAG).
- **Tool**: function the LLM can call.
- **MCP**: protocol to publish tools/resources to AI clients.

