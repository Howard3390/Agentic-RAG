package com.agentic.rag;

import com.agentic.rag.config.DotEnv;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AgenticRagApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(AgenticRagApplication.class);
        DotEnv.applyTo(application, args);
        application.run(args);
    }
}