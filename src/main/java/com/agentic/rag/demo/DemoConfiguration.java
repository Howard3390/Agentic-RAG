package com.agentic.rag.demo;

import com.agentic.rag.config.ExecutionMode;
import com.agentic.rag.config.ReadinessChecker;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.model.AnswerGateway;
import com.agentic.rag.model.JudgeGateway;
import com.agentic.rag.retrieval.Retriever;
import com.agentic.rag.retrieval.RetrieverRegistry;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Demo profile: local fixed retriever fixtures and fixed model responses. */
@Configuration
@Profile("demo")
public class DemoConfiguration {

    @Bean
    public ExecutionMode executionMode() {
        return ExecutionMode.DEMO;
    }

    @Bean
    public ReadinessChecker readinessChecker() {
        return command -> List.of();
    }

    @Bean
    public JudgeGateway judgeGateway() {
        return new DemoJudgeGateway();
    }

    @Bean
    public AnswerGateway answerGateway() {
        return new DemoAnswerGateway();
    }

    @Bean(name = "denseRetriever")
    public Retriever denseRetriever() {
        return new DemoRetriever(Stage.DENSE);
    }

    @Bean(name = "linearRetriever")
    public Retriever linearRetriever() {
        return new DemoRetriever(Stage.LINEAR);
    }

    @Bean(name = "lightRetriever")
    public Retriever lightRetriever() {
        return new DemoRetriever(Stage.LIGHT);
    }

    @Bean
    public RetrieverRegistry retrieverRegistry(
            @org.springframework.beans.factory.annotation.Qualifier("denseRetriever") Retriever dense,
            @org.springframework.beans.factory.annotation.Qualifier("linearRetriever") Retriever linear,
            @org.springframework.beans.factory.annotation.Qualifier("lightRetriever") Retriever light) {
        return new RetrieverRegistry(dense, linear, light);
    }
}