package com.group.oa;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.server.AbstractConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import java.time.Clock;
import java.time.ZoneId;

@SpringBootApplication
public class OaApplication {
    public static void main(String[] args) { SpringApplication.run(OaApplication.class, args); }
    @Bean Clock clock() { return Clock.system(ZoneId.of("Asia/Shanghai")); }
    @Bean WebServerFactoryCustomizer<AbstractConfigurableWebServerFactory> localOnly() {
        return factory -> {
            if (factory.getAddress() == null || !"127.0.0.1".equals(factory.getAddress().getHostAddress()))
                throw new IllegalStateException("The synthetic OA pilot requires server.address=127.0.0.1");
        };
    }
}
