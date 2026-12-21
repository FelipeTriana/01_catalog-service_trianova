package com.trianova.catalog;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Arquitectura hexagonal como test (bitácora, entrada 36): las dependencias apuntan hacia
 * adentro. El dominio no conoce frameworks ni adaptadores; los adaptadores no se conocen
 * entre sí. Si alguien rompe la regla, el build falla en lugar de descubrirse meses después.
 */
@AnalyzeClasses(packages = "com.trianova.catalog", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String DOMAIN = "com.trianova.catalog.domain..";
    private static final String USE_CASES = "com.trianova.catalog.usecase..";
    private static final String WEB = "com.trianova.catalog.web..";
    private static final String R2DBC = "com.trianova.catalog.r2dbc..";
    private static final String RABBIT = "com.trianova.catalog.rabbitmq..";
    private static final String[] FRAMEWORKS = {
            "org.springframework..", "io.r2dbc..", "org.springframework.amqp..", "jakarta.."};

    @ArchTest
    static final ArchRule domainDoesNotKnowFrameworks = noClasses().that().resideInAPackage(DOMAIN)
            .should().dependOnClassesThat().resideInAnyPackage(FRAMEWORKS)
            .because("el dominio es Java puro: las reglas del negocio no dependen de ningún framework");

    @ArchTest
    static final ArchRule useCasesDoNotKnowFrameworks = noClasses().that().resideInAPackage(USE_CASES)
            .should().dependOnClassesThat().resideInAnyPackage(FRAMEWORKS)
            .because("los casos de uso se registran como beans desde app-service, sin anotaciones");

    @ArchTest
    static final ArchRule domainDoesNotKnowOtherLayers = noClasses().that().resideInAPackage(DOMAIN)
            .should().dependOnClassesThat().resideInAnyPackage(USE_CASES, WEB, R2DBC, RABBIT);

    @ArchTest
    static final ArchRule useCasesDoNotKnowAdapters = noClasses().that().resideInAPackage(USE_CASES)
            .should().dependOnClassesThat().resideInAnyPackage(WEB, R2DBC, RABBIT);

    @ArchTest
    static final ArchRule webDoesNotKnowPersistenceOrMessaging = noClasses().that().resideInAPackage(WEB)
            .should().dependOnClassesThat().resideInAnyPackage(R2DBC, RABBIT);

    @ArchTest
    static final ArchRule persistenceDoesNotKnowTheOtherAdapters = noClasses().that().resideInAPackage(R2DBC)
            .should().dependOnClassesThat().resideInAnyPackage(WEB, RABBIT);

    @ArchTest
    static final ArchRule messagingDoesNotKnowTheOtherAdapters = noClasses().that().resideInAPackage(RABBIT)
            .should().dependOnClassesThat().resideInAnyPackage(WEB, R2DBC);
}
