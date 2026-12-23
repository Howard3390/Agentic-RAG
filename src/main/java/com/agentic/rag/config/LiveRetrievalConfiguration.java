package com.agentic.rag.config;

import com.agentic.rag.mcp.AgentScopeMcpToolInvoker;
import com.agentic.rag.mcp.McpToolInvoker;
import com.agentic.rag.model.LiveAgentRuntime;
import com.agentic.rag.retrieval.DenseRetriever;
import com.agentic.rag.retrieval.LightRetriever;
import com.agentic.rag.retrieval.LinearRetriever;
import com.agentic.rag.retrieval.Retriever;
import com.agentic.rag.retrieval.RetrieverRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Live profile: three MCP stdio retrievers, readiness checks and retriever registry. */
@Configuration
@Profile("live")
public class LiveRetrievalConfiguration {

    @Bean
    public McpToolInvoker mcpToolInvoker(RagProperties properties) {
        return new AgentScopeMcpToolInvoker(properties);
    }

    @Bean(name = "denseRetriever")
    public Retriever denseRetriever(RagProperties properties, McpToolInvoker invoker) {
        return new DenseRetriever(properties, invoker);
    }

    @Bean(name = "linearRetriever")
    public Retriever linearRetriever(RagProperties properties, McpToolInvoker invoker) {
        return new LinearRetriever(properties, invoker);
    }

    @Bean(name = "lightRetriever")
    public Retriever lightRetriever(RagProperties properties, McpToolInvoker invoker) {
        return new LightRetriever(properties, invoker);
    }

    @Bean
    public RetrieverRegistry retrieverRegistry(
            @Qualifier("denseRetriever") Retriever dense,
            @Qualifier("linearRetriever") Retriever linear,
            @Qualifier("lightRetriever") Retriever light) {
        return new RetrieverRegistry(dense, linear, light);
    }

    @Bean
    public ReadinessChecker readinessChecker(RagProperties properties, LiveAgentRuntime runtime) {
        return new LiveReadinessChecker(properties, runtime);
    }
}