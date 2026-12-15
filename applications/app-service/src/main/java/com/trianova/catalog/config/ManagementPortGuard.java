package com.trianova.catalog.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Las métricas se leen sin token porque viven en el puerto de administración, que no se
 * expone a internet (bitácora, entrada 35). Si ese puerto coincidiera con el de la API,
 * quedarían públicas: el arranque se detiene antes.
 */
@Configuration
public class ManagementPortGuard {

    @Bean
    static BeanFactoryPostProcessor requireSeparateManagementPort(Environment environment) {
        return beanFactory -> {
            Integer api = environment.getProperty("server.port", Integer.class, 8080);
            Integer management = environment.getProperty("management.server.port", Integer.class);
            // 0 significa "puerto aleatorio" (pruebas): siempre es otro servidor.
            if (management == null || (management != 0 && management.equals(api))) {
                throw new IllegalStateException(
                        "MANAGEMENT_PORT must differ from the API port so the actuator is not exposed with the API");
            }
        };
    }
}
