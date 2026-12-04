package io.github.siloverse.brokerage.app.config.modulith

import org.springframework.modulith.core.ApplicationModuleDetectionStrategy
import org.springframework.modulith.core.ApplicationModuleInformation
import org.springframework.modulith.core.JavaPackage
import org.springframework.modulith.core.NamedInterfaces
import java.util.stream.Stream

class ConventionBasedModuleDetectionStrategy :
    ApplicationModuleDetectionStrategy {

    override fun getModuleBasePackages(
        rootPackage: JavaPackage
    ): Stream<JavaPackage> =
        ApplicationModuleDetectionStrategy
            .directSubPackage()
            .getModuleBasePackages(rootPackage)

    override fun detectNamedInterfaces(
        basePackage: JavaPackage,
        information: ApplicationModuleInformation
    ): NamedInterfaces {

        val defaults = NamedInterfaces.of(basePackage, information)

        val interfaces = NamedInterfaces.builder(basePackage)
            .including { it.name == "${basePackage.name}.api" }
            .build()

        return defaults.and(
            interfaces.filter { it.isNamed }
        )
    }
}