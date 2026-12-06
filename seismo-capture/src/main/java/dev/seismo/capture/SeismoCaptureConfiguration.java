package dev.seismo.capture;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.ClassUtils;

/**
 * Listed in Spring Boot's auto-configuration imports (full contexts) and in the MockMvc slice imports of Boot 3.5
 * and Boot 4 (for {@code @WebMvcTest} and {@code @AutoConfigureMockMvc}). Uses no Spring Boot API at all, so the
 * same class works on both Boot lines; Boot registers a {@code Filter} bean in the embedded server and in
 * context-built MockMvc by itself.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(SeismoCaptureConfiguration.Enabled.class)
public class SeismoCaptureConfiguration {

    @Bean
    public SeismoCaptureFilter seismoCaptureFilter() {
        return new SeismoCaptureFilter();
    }

    @Bean
    public static MappingsRecorder seismoMappingsRecorder() {
        return new MappingsRecorder();
    }

    /** On only when Seismo's runner set an output directory and the app is a Spring MVC servlet app. */
    static final class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            ClassLoader cl = context.getClassLoader();
            return CaptureSettings.enabled()
                    && ClassUtils.isPresent("jakarta.servlet.Filter", cl)
                    && ClassUtils.isPresent("org.springframework.web.servlet.DispatcherServlet", cl);
        }
    }
}
