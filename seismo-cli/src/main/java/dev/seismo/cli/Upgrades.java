package dev.seismo.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Dependency changes between A and B, and the upgrades they add up to (F1a, D40). Read from the resolved dependency
 * records ({@code dep.resolved}) of both sides; a change is direct when the project declares the artifact itself
 * ({@code direct} on the record), transitive when it does not, and unknown for observations written before the
 * {@code direct} field existed.
 */
final class Upgrades {

    /** One resolved artifact that differs. {@code from} is null when added, {@code to} null when removed. */
    record Change(String artifact, String from, String to, Boolean direct) {

        String groupId() {
            return artifact.split(":")[0];
        }

        String artifactId() {
            String[] p = artifact.split(":");
            return p.length > 1 ? p[1] : artifact;
        }

        /** Both sides present with different versions (not an addition, removal or scope-only change). */
        boolean versionChange() {
            return from != null && to != null && !version(from).equals(version(to));
        }
    }

    /** A named upgrade: "Spring Boot 4.1.1 → 4.2.0", covering {@code artifacts} changed artifacts. */
    record Upgrade(String name, String from, String to, int artifacts) {

        String text() {
            return name + " " + from + " → " + to;
        }
    }

    record Summary(List<Change> changes, List<Upgrade> upgrades) {

        long direct() {
            return changes.stream().filter(c -> Boolean.TRUE.equals(c.direct())).count();
        }

        long transitive() {
            return changes.stream().filter(c -> Boolean.FALSE.equals(c.direct())).count();
        }

        /** Whether every change says whether it is direct (false for observations written before 6 Dec 2026). */
        boolean directKnown() {
            return changes.stream().allMatch(c -> c.direct() != null);
        }

        /** "12 dependencies changed (9 transitive)", or without the split when it is unknown; null when none. */
        String line() {
            if (changes.isEmpty()) {
                return null;
            }
            String n = changes.size() + (changes.size() == 1 ? " dependency changed" : " dependencies changed");
            return directKnown() ? n + " (" + transitive() + " transitive)" : n;
        }

        /** "Spring Boot 4.1.1 → 4.2.0", "… and 2 more upgrades", or null when nothing was upgraded. */
        String headline() {
            if (upgrades.isEmpty()) {
                return null;
            }
            int more = upgrades.size() - 1;
            return upgrades.get(0).text() + (more == 0 ? "" : " and " + more + " more upgrade" + (more == 1 ? "" : "s"));
        }
    }

    /** Display names of well-known dependency families, by groupId. */
    private static final Map<String, String> FAMILIES = Map.ofEntries(
            Map.entry("org.springframework.boot", "Spring Boot"),
            Map.entry("org.springframework", "Spring Framework"),
            Map.entry("org.springframework.security", "Spring Security"),
            Map.entry("org.springframework.data", "Spring Data"),
            Map.entry("org.springframework.cloud", "Spring Cloud"),
            Map.entry("com.fasterxml.jackson.core", "Jackson"),
            Map.entry("tools.jackson.core", "Jackson"),
            Map.entry("org.hibernate.orm", "Hibernate ORM"),
            Map.entry("org.springdoc", "springdoc-openapi"));

    /** F10: Python distributions (group {@code pypi}) are named one by one, by their usual spelling. */
    static final String PYPI = "pypi";
    private static final Map<String, String> PYTHON_NAMES = Map.ofEntries(
            Map.entry("fastapi", "FastAPI"), Map.entry("starlette", "Starlette"), Map.entry("pydantic", "Pydantic"),
            Map.entry("pydantic-core", "pydantic-core"), Map.entry("sqlalchemy", "SQLAlchemy"),
            Map.entry("django", "Django"), Map.entry("djangorestframework", "Django REST framework"),
            Map.entry("flask", "Flask"), Map.entry("werkzeug", "Werkzeug"), Map.entry("httpx", "HTTPX"),
            Map.entry("uvicorn", "Uvicorn"));

    private Upgrades() {
    }

    /** {@code "4.1.1 (compile)"} → {@code "4.1.1"}. */
    static String version(String resolved) {
        int p = resolved.indexOf(" (");
        return p < 0 ? resolved : resolved.substring(0, p);
    }

    static Summary of(Observations a, Observations b) {
        List<Change> changes = new ArrayList<>();
        TreeSet<String> keys = new TreeSet<>(a.dependencies().keySet());
        keys.addAll(b.dependencies().keySet());
        for (String k : keys) {
            String from = a.dependencies().get(k);
            String to = b.dependencies().get(k);
            if (Objects.equals(from, to)) {
                continue;
            }
            Boolean direct = to != null ? b.direct(k) : a.direct(k);
            changes.add(new Change(k, from, to, direct));
        }
        return new Summary(changes, upgrades(changes, a.bootVersion(), b.bootVersion()));
    }

    /**
     * Spring Boot first when its version changed; then the direct version changes, grouped by groupId (one upgrade
     * per group when all its artifacts moved between the same two versions, else one per artifact). Transitive
     * changes are never named as upgrades: they are the consequence, listed as dependency changes.
     */
    static List<Upgrade> upgrades(List<Change> changes, String bootBefore, String bootAfter) {
        List<Upgrade> out = new ArrayList<>();
        boolean boot = bootBefore != null && bootAfter != null && !bootBefore.equals(bootAfter);
        if (boot) {
            int n = (int) changes.stream().filter(c -> c.groupId().equals("org.springframework.boot")).count();
            out.add(new Upgrade("Spring Boot", bootBefore, bootAfter, Math.max(n, 1)));
        }
        Map<String, List<Change>> byGroup = new TreeMap<>();
        for (Change c : changes) {
            if (Boolean.TRUE.equals(c.direct()) && c.versionChange()
                    && !(boot && c.groupId().equals("org.springframework.boot"))) {
                byGroup.computeIfAbsent(c.groupId(), g -> new ArrayList<>()).add(c);
            }
        }
        for (Map.Entry<String, List<Change>> e : byGroup.entrySet()) {
            List<Change> g = e.getValue();
            if (e.getKey().equals(PYPI)) {
                for (Change c : g) {
                    out.add(new Upgrade(PYTHON_NAMES.getOrDefault(c.artifactId(), c.artifactId()), version(c.from()),
                            version(c.to()), 1));
                }
                continue;
            }
            boolean same = g.stream().allMatch(c -> version(c.from()).equals(version(g.get(0).from()))
                    && version(c.to()).equals(version(g.get(0).to())));
            if (same) {
                String name = FAMILIES.getOrDefault(e.getKey(),
                        g.size() == 1 ? e.getKey() + ":" + g.get(0).artifactId() : e.getKey());
                out.add(new Upgrade(name, version(g.get(0).from()), version(g.get(0).to()), g.size()));
            } else {
                for (Change c : g) {
                    out.add(new Upgrade(e.getKey() + ":" + c.artifactId(), version(c.from()), version(c.to()), 1));
                }
            }
        }
        return out;
    }
}
