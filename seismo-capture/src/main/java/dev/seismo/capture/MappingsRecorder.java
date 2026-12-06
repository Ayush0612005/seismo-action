package dev.seismo.capture;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.SpringVersion;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Records the app's registered request mappings when its context starts, so the report can say "exercised 14 of
 * 37 endpoints". Test contexts are created many times; identical mapping sets are written once per JVM.
 */
public class MappingsRecorder implements ApplicationListener<ContextRefreshedEvent>, ApplicationContextAware {

    private static final Set<String> written = ConcurrentHashMap.newKeySet();

    private ApplicationContext context;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        this.context = applicationContext;
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.getApplicationContext() != context) {
            return;
        }
        ObservationWriter writer = ObservationWriter.global();
        if (writer == null) {
            return;
        }
        Set<String> endpoints = new TreeSet<>();
        List<String> entries = new ArrayList<>();
        for (Map.Entry<String, RequestMappingHandlerMapping> m
                : context.getBeansOfType(RequestMappingHandlerMapping.class).entrySet()) {
            for (Map.Entry<RequestMappingInfo, HandlerMethod> e : m.getValue().getHandlerMethods().entrySet()) {
                Set<String> methods = new TreeSet<>();
                for (RequestMethod rm : e.getKey().getMethodsCondition().getMethods()) {
                    methods.add(rm.name());
                }
                if (methods.isEmpty()) {
                    methods.add("*");
                }
                Set<String> patterns = new TreeSet<>(e.getKey().getPatternValues());
                HandlerMethod h = e.getValue();
                // The app's endpoints only: handlers from library jars (Boot's /error, springdoc, actuator) stay in
                // the detail list but don't count towards coverage. Not by package name: the petclinic apps live
                // in org.springframework.samples.
                if (!fromLibraryJar(h.getBeanType())) {
                    for (String method : methods) {
                        for (String pattern : patterns) {
                            endpoints.add(method + " " + pattern);
                        }
                    }
                }
                entries.add(Json.object()
                        .put("mapping", m.getKey())
                        .strings("methods", methods)
                        .strings("patterns", patterns)
                        .put("handler", h.getBeanType().getName() + "#" + h.getMethod().getName())
                        .end());
            }
        }
        entries.sort(null);
        String value = Json.object()
                .put("springVersion", SpringVersion.getVersion())
                .put("bootVersion", bootVersion())
                .strings("endpoints", endpoints)
                .raw("mappings", "[" + String.join(",", entries) + "]")
                .end();
        if (written.add(value)) {
            writer.write("http.mappings", null, "http.mappings", value);
        }
    }

    /**
     * True when the class was loaded from a jar. The app's own classes come from a classes directory during
     * {@code mvn test}. Limitation: in a multi-module {@code verify} build, sibling modules may be on the classpath
     * as jars and would count as libraries.
     */
    static boolean fromLibraryJar(Class<?> type) {
        try {
            var source = type.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return true; // JDK or synthetic
            }
            String loc = source.getLocation().toString();
            return loc.endsWith(".jar") || loc.endsWith(".jar!/") || loc.startsWith("jar:");
        } catch (SecurityException e) {
            return true;
        }
    }

    /** Read reflectively: the jar compiles against Spring Framework only. */
    private static String bootVersion() {
        try {
            return (String) Class.forName("org.springframework.boot.SpringBootVersion")
                    .getMethod("getVersion").invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }
}
