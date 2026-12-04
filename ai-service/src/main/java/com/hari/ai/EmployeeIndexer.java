package com.hari.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Embeds employee and role rows into the vector store (RAG). Salary is intentionally excluded. */
@Component
public class EmployeeIndexer {

    private static final Logger log = LoggerFactory.getLogger(EmployeeIndexer.class);

    private final JdbcTemplate jdbc;
    private final VectorStore vectorStore;

    public EmployeeIndexer(JdbcTemplate jdbc, VectorStore vectorStore) {
        this.jdbc = jdbc;
        this.vectorStore = vectorStore;
    }

    @Scheduled(initialDelay = 20000, fixedDelayString = "${ai.index.refresh-ms}")
    public void reindex() {
        try {
            List<Document> docs = new ArrayList<>();

            for (Map<String, Object> r : jdbc.queryForList("SELECT id, name FROM role")) {
                docs.add(new Document("role-" + r.get("id"),
                        "Role #" + r.get("id") + " is named " + r.get("name") + ".",
                        Map.of("type", "role", "roleId", String.valueOf(r.get("id")))));
            }

            String sql = "SELECT e.id, e.name, r.name AS role_name FROM employee e LEFT JOIN role r ON r.id = e.role_id";
            for (Map<String, Object> e : jdbc.queryForList(sql)) {
                Object role = e.get("role_name");
                String text = "Employee #" + e.get("id") + " is named " + e.get("name") + ". "
                        + (role == null ? "They have no role assigned." : "Their role is " + role + ".");
                docs.add(new Document("employee-" + e.get("id"), text,
                        Map.of("type", "employee", "employeeId", String.valueOf(e.get("id")))));
            }

            // Document ids are deterministic strings -> re-adding overwrites existing rows.
            // Spring AI's pgvector expects UUID ids, so convert deterministically.
            List<Document> withUuid = docs.stream()
                    .map(d -> new Document(java.util.UUID.nameUUIDFromBytes(d.getId().getBytes()).toString(),
                            d.getText(), d.getMetadata()))
                    .toList();
            if (!withUuid.isEmpty()) {
                vectorStore.delete(withUuid.stream().map(Document::getId).toList());
                vectorStore.add(withUuid);
            }
            log.info("Indexed {} documents", withUuid.size());
        } catch (Exception ex) {
            log.warn("Indexing failed: {}", ex.getMessage());
        }
    }
}

