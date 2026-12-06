package dev.seismo.capture;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.test.web.servlet.setup.ConfigurableMockMvcBuilder;

/**
 * Spring Boot 3.5 adapter: adds {@link SeismoMockMvcResultHandler} to the MockMvc that Boot builds from the context. Listed
 * only in this Boot line's {@code AutoConfigureMockMvc} imports file, so the other line never loads it. Boot
 * applies every {@code MockMvcBuilderCustomizer} bean whatever {@code addFilters} says. Highest precedence puts the
 * handler first, so a later handler that throws cannot hide the exchange.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(SeismoCaptureConfiguration.Enabled.class)
public class SeismoMockMvcCaptureBoot35 implements org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer, Ordered {

    @Override
    public void customize(ConfigurableMockMvcBuilder<?> builder) {
        builder.alwaysDo(new SeismoMockMvcResultHandler());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
