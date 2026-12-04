package cn.kong.eon;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class EonApplication {

    public static void main(String[] args) {
        SpringApplication.run(EonApplication.class, args);
    }
}
