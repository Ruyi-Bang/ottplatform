package RuyiBang.ottPlatform.starcloset;

import RuyiBang.ottPlatform.core.security.JwtAuthenticationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.List;

/** Scoped browser access; existing OTT authentication and routes are not changed. */
@Configuration
public class StarClosetWebConfig {
    @Bean
    @Order(1)
    SecurityFilterChain starClosetSecurity(HttpSecurity http, JwtAuthenticationFilter jwt) throws Exception {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(List.of("https://starcloset.online","https://www.starcloset.online",
            "https://starcloset-gh9p.onrender.com"));
        cors.setAllowedMethods(List.of("GET","POST","PUT","PATCH","DELETE","OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization","Content-Type","Accept"));
        cors.setAllowCredentials(false);
        cors.setMaxAge(600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/starcloset/manual/**",cors);
        source.registerCorsConfiguration("/public/starcloset/**",cors);
        return http.securityMatcher("/api/starcloset/manual/**","/public/starcloset/**")
            .cors(c -> c.configurationSource(source))
            .csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .requestMatchers(org.springframework.http.HttpMethod.GET,"/public/starcloset/**").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST,"/public/starcloset/analytics/click/{itemId}").permitAll()
                .anyRequest().hasAuthority("ROLE_ADMIN"))
            .addFilterBefore(jwt,UsernamePasswordAuthenticationFilter.class)
            .build();
    }
}
