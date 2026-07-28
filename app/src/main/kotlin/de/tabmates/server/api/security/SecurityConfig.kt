package de.tabmates.server.api.security

import de.tabmates.server.user.api.config.ApiKeyFilter
import de.tabmates.server.user.api.config.ClientVersionFilter
import de.tabmates.server.user.api.config.JwtAuthFilter
import jakarta.servlet.DispatcherType
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

@Configuration
class SecurityConfig {
    @Bean
    fun filterChain(
        httpSecurity: HttpSecurity,
        clientVersionFilter: ClientVersionFilter,
        apiKeyFilter: ApiKeyFilter,
        jwtAuthFilter: JwtAuthFilter,
    ): SecurityFilterChain {
        return httpSecurity
            .csrf { it.disable() }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .cors { }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { auth ->
                auth
                    // `/actuator/metrics` is what makes the client-version rollout measurable —
                    // without it `tabmates.client_version.check` answers 401 and step 1 of the
                    // rollout cannot be run at all. Reachable only when an operator opts in via
                    // `TABMATES_ACTUATOR_ENDPOINTS` (default: health), and actuator must not be
                    // exposed to the public internet when they do.
                    .requestMatchers("/actuator/health/**", "/actuator/metrics/**")
                    .permitAll()
                    .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                    .permitAll()
                    .requestMatchers("/api/app-version")
                    .permitAll()
                    .requestMatchers(
                        "/api/auth/change-password",
                        "/api/auth/change-username",
                        "/api/auth/change-email",
                        "/api/auth/migrate-to-registered",
                        "/api/auth/account",
                    ).authenticated()
                    .requestMatchers("/api/auth/**")
                    .permitAll()
                    .dispatcherTypeMatchers(
                        DispatcherType.ERROR,
                        DispatcherType.FORWARD,
                    ).permitAll()
                    .anyRequest()
                    .authenticated()
            }.addFilterBefore(apiKeyFilter, UsernamePasswordAuthenticationFilter::class.java)
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter::class.java)
            // Ahead of the API-key check so an out-of-date client always gets 426 rather than 401.
            // /api/auth/refresh is not exempt from the version gate, so a blocked client's token
            // will expire; without this ordering its update dialog would be unreachable.
            .addFilterBefore(clientVersionFilter, ApiKeyFilter::class.java)
            .exceptionHandling { configurer ->
                configurer
                    .authenticationEntryPoint(HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
            }.build()
    }

    /**
     * Boot auto-registers `Filter` beans at the servlet level, so without these both auth
     * filters ran twice per request — once before the security chain and once inside it.
     * Disable the servlet-level registration; the chain wiring above is the only one.
     */
    @Bean
    fun apiKeyFilterRegistration(filter: ApiKeyFilter): FilterRegistrationBean<ApiKeyFilter> =
        FilterRegistrationBean(filter).apply { isEnabled = false }

    @Bean
    fun jwtAuthFilterRegistration(filter: JwtAuthFilter): FilterRegistrationBean<JwtAuthFilter> =
        FilterRegistrationBean(filter).apply { isEnabled = false }

    @Bean
    fun clientVersionFilterRegistration(filter: ClientVersionFilter): FilterRegistrationBean<ClientVersionFilter> =
        FilterRegistrationBean(filter).apply { isEnabled = false }

    /**
     * Browser clients (the web app) can only call the API cross-origin when these headers
     * are served. Origins come from `tabmates.cors.allowed-origins` (comma-separated); an
     * empty value keeps cross-origin requests blocked, which is the right default for
     * non-browser clients. Cookies are not used (JWT + API key headers), so credentials
     * stay disallowed.
     */
    @Bean
    fun corsConfigurationSource(
        @Value("\${tabmates.cors.allowed-origins:}") allowedOrigins: String,
    ): CorsConfigurationSource {
        val configuration =
            CorsConfiguration().apply {
                this.allowedOrigins = allowedOrigins.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                allowedHeaders =
                    listOf(
                        "Authorization",
                        "Content-Type",
                        "x-api-key",
                        "cf-turnstile-response",
                        // Web declares its version but sends no build token — a secret in a browser
                        // bundle is readable in DevTools.
                        ClientVersionFilter.VERSION_HEADER,
                    )
                // Response headers are hidden from browser JS unless explicitly exposed, so without
                // this the web client could never see that a newer release exists.
                exposedHeaders = listOf(ClientVersionFilter.LATEST_VERSION_HEADER)
                maxAge = 3600
            }
        return UrlBasedCorsConfigurationSource().apply {
            registerCorsConfiguration("/**", configuration)
        }
    }
}
