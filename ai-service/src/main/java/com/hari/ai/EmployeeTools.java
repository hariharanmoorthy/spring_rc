package com.hari.ai;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class EmployeeTools {

    private final JdbcTemplate jdbc;

    private final String backendUrl;

    public EmployeeTools(JdbcTemplate jdbc,
                         @org.springframework.beans.factory.annotation.Value("${backend.url:http://localhost:8080}") String backendUrl) {
        this.jdbc = jdbc;
        this.backendUrl = backendUrl;
    }

    @Tool(description = "Search employees by (partial, case-insensitive) name. Returns id, name and role.")
    public List<Map<String, Object>> searchEmployees(@ToolParam(description = "Name or part of name") String name) {
        return jdbc.queryForList("""
                SELECT e.id, e.name, r.name AS role FROM employee e
                LEFT JOIN role r ON r.id = e.role_id
                WHERE e.name ILIKE ? ORDER BY e.id LIMIT 50""", "%" + name + "%");
    }

    @Tool(description = "Get one employee by id, including role name.")
    public List<Map<String, Object>> getEmployeeById(@ToolParam(description = "Employee id") long id) {
        return jdbc.queryForList("""
                SELECT e.id, e.name, r.name AS role FROM employee e
                LEFT JOIN role r ON r.id = e.role_id WHERE e.id = ?""", id);
    }

    @Tool(description = "List all roles.")
    public List<Map<String, Object>> listRoles() {
        return jdbc.queryForList("SELECT id, name FROM role ORDER BY id");
    }

    @Tool(description = "List employees having the given role name (case-insensitive).")
    public List<Map<String, Object>> listEmployeesByRole(@ToolParam(description = "Role name") String role) {
        return jdbc.queryForList("""
                SELECT e.id, e.name FROM employee e JOIN role r ON r.id = e.role_id
                WHERE r.name ILIKE ? ORDER BY e.id LIMIT 100""", role);
    }

    @Tool(description = "Count employees per role, including employees with no role.")
    public List<Map<String, Object>> countEmployeesByRole() {
        return jdbc.queryForList("""
                SELECT COALESCE(r.name, '(no role)') AS role, COUNT(*) AS employees
                FROM employee e LEFT JOIN role r ON r.id = e.role_id
                GROUP BY r.name ORDER BY employees DESC""");
    }

    @Tool(description = "Assign a role to an employee in ONE call. Takes the employee id and the role NAME (e.g. 'employee'); no prior lookups needed. Returns the outcome.")
    public String assignRole(@ToolParam(description = "Employee id") int employeeId,
                             @ToolParam(description = "Role name") String roleName) {
        List<Map<String, Object>> emp = jdbc.queryForList(
                "SELECT role_id FROM employee WHERE id = ?", employeeId);
        if (emp.isEmpty()) {
            return "Employee " + employeeId + " not found.";
        }
        if (emp.get(0).get("role_id") != null) {
            return "Employee " + employeeId + " already has a role assigned; not changed.";
        }
        List<Map<String, Object>> roles = jdbc.queryForList(
                "SELECT id FROM role WHERE name ILIKE ?", roleName);
        if (roles.isEmpty()) {
            return "Role '" + roleName + "' does not exist.";
        }
        int roleId = ((Number) roles.get(0).get("id")).intValue();
        try {
            return org.springframework.web.client.RestClient.create(backendUrl)
                    .put().uri("/api/v1/employees/{id}/assign-role", employeeId)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(Map.of("roleId", roleId))
                    .retrieve().body(String.class);
        } catch (org.springframework.web.client.RestClientResponseException e) {
            return "Failed: " + e.getStatusCode() + " " + e.getResponseBodyAsString();
        }
    }

    @Tool(description = "Total number of employees.")
    public long countEmployees() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM employee", Long.class);
        return n == null ? 0 : n;
    }
}

