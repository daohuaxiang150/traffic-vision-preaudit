package com.zhengshen.config;

import com.zhengshen.security.JwtAuthenticationFilter;
import com.zhengshen.security.MediaTicketAuthenticationFilter;
import com.zhengshen.security.RestAccessDeniedHandler;
import com.zhengshen.security.RestAuthenticationEntryPoint;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterRegistration(
            JwtAuthenticationFilter filter
    ) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<MediaTicketAuthenticationFilter> mediaTicketAuthenticationFilterRegistration(
            MediaTicketAuthenticationFilter filter
    ) {
        FilterRegistrationBean<MediaTicketAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            MediaTicketAuthenticationFilter mediaTicketAuthenticationFilter,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            RestAuthenticationEntryPoint authenticationEntryPoint,
            RestAccessDeniedHandler accessDeniedHandler
    ) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/register", "/api/v1/auth/refresh").permitAll()
                        .requestMatchers("/api/v1/citizen/**").hasRole("CITIZEN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/location/regions/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/officer/queue/*/claim").hasRole("OFFICER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/officer/reviews/*/signoff").hasRole("OFFICER")
                        .requestMatchers("/api/v1/officer/**").hasAnyRole("OFFICER", "ADMIN")
                        .requestMatchers("/api/v1/admin/analytics/**").hasAnyRole("ADMIN", "OFFICER")
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/internal/orchestrator/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/media/**").authenticated()
                        .anyRequest().authenticated())
                .addFilterBefore(mediaTicketAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
