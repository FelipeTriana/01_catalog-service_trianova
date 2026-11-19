package com.trianova.catalog.config;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/**
 * Registra los casos de uso como beans sin que el dominio dependa de Spring:
 * las clases de domain-usecase no llevan anotaciones, se incluyen por nombre
 * (*UseCase) y Spring las construye por su único constructor.
 */
@Configuration
@ComponentScan(basePackages = "com.trianova.catalog.usecase",
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "^.+UseCase$"),
        useDefaultFilters = false)
public class UseCasesConfig {
}
