package de.tabmates.server.api.config

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.mock.env.MockEnvironment

/**
 * Runs Spring's configuration-class parsing and CGLIB enhancement over every `@Configuration`
 * class in the application, without instantiating any bean.
 *
 * Spring 7.1 refuses to proxy a Kotlin `@Configuration` class whose constructor has default
 * values — exactly the shape of a `@ConfigurationProperties` data class — and does so at context
 * refresh, so no unit test of a single module sees it and the first signal is a production boot
 * crash. Such holders must be `@Configuration(proxyBeanMethods = false)`.
 *
 * Lives in `app` because only `app` sees every module's classes.
 */
class ConfigurationClassEnhancementTest {
    @Test
    fun `every configuration class can be enhanced`() {
        val environment = MockEnvironment()
        val scanner =
            ClassPathScanningCandidateComponentProvider(false, environment).apply {
                addIncludeFilter(AnnotationTypeFilter(Configuration::class.java))
            }
        val candidates = scanner.findCandidateComponents("de.tabmates.server")
        assertTrue(candidates.isNotEmpty(), "scan found no @Configuration classes")

        val beanFactory = DefaultListableBeanFactory()
        candidates.forEach { beanFactory.registerBeanDefinition(it.beanClassName!!, it) }

        ConfigurationClassPostProcessor()
            .apply { setEnvironment(environment) }
            .postProcessBeanFactory(beanFactory)
    }
}
