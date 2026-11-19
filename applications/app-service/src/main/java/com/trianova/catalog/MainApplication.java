package com.trianova.catalog;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Punto de entrada del servicio. Al estar en el paquete raíz, el escaneo de
 * componentes y de repositorios R2DBC cubre todos los módulos (web, r2dbc, rabbitmq).
 */
@SpringBootApplication
public class MainApplication {

    public static void main(String[] args) {
        SpringApplication.run(MainApplication.class, args);
    }
}
