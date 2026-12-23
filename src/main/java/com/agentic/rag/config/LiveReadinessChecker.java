package com.agentic.rag.config;

import com.agentic.rag.domain.Stage;
import com.agentic.rag.model.LiveAgentRuntime;
import com.agentic.rag.workflow.RagCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Live readiness check: reports specific missing configuration or index resources for the
 * stages selected by a request, without printing absolute private paths. Live mode never falls
 * back to demo data.
 */
public class LiveReadinessChecker implements ReadinessChecker {

    private static final List<String> LOCAL_INDEX_FILES = List.of(
            "vdb_entities.json",
            "vdb_chunks.json",
            "graph_chunk_entity_relation.graphml",
            "kv_store_text_chunks.json");

    private final RagProperties properties;
    private final LiveAgentRuntime runtime;

    public LiveReadinessChecker(RagProperties properties, LiveAgentRuntime runtime) {
        this.properties = properties;
        this.runtime = runtime;
    }

    @Override
    public List<String> missingItems(RagCommand command) {
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        // retrieveOnly only performs dense retrieval: Judge / Answer model settings are not needed.
        if (!command.retrieveOnly()) {
            missing.addAll(runtime.missingConfigItems());
        }
        RagProperties.Mcp mcp = properties.getMcp();
        DatasetCatalog.DatasetEntry dataset = command.dataset();
        Stage maxStage = command.maxStage();
        boolean needLinear = !command.retrieveOnly() && maxStage.ordinal() >= Stage.LINEAR.ordinal();
        boolean needLight = !command.retrieveOnly() && maxStage == Stage.LIGHT;

        checkLightRag(missing, mcp, dataset, needLight);
        checkScript(missing, mcp, mcp.getDense().getScript(), "lightrag_dense.py");
        if (needLight) {
            checkScript(missing, mcp, mcp.getLight().getScript(), "lightrag_local.py");
        }
        if (needLinear) {
            checkLinear(missing, mcp, dataset);
        }
        return List.copyOf(missing);
    }

    private void checkLightRag(
            LinkedHashSet<String> missing,
            RagProperties.Mcp mcp,
            DatasetCatalog.DatasetEntry dataset,
            boolean needLight) {
        checkExecutable(missing, mcp.getLightragPython(), "LIGHTRAG_PYTHON");
        String sourceDir = mcp.getLightragSourceDir();
        if (isBlank(sourceDir)) {
            missing.add("LIGHTRAG_SOURCE_DIR");
        } else if (!Files.isRegularFile(Path.of(sourceDir.trim()).resolve("lightrag").resolve("__init__.py"))) {
            missing.add("LIGHTRAG_SOURCE_DIR（需指向包含 lightrag/__init__.py 的 LightRAG 源码目录）");
        }
        String envFile = mcp.getLightragEnvFile();
        if (isBlank(envFile)) {
            missing.add("LIGHTRAG_ENV_FILE");
        } else if (!Files.isRegularFile(Path.of(envFile.trim()))) {
            missing.add("LIGHTRAG_ENV_FILE（embedding 配置文件不存在）");
        }
        String indexRoot = mcp.getLightragIndexRoot();
        if (isBlank(indexRoot)) {
            missing.add("LIGHTRAG_INDEX_ROOT");
            return;
        }
        Path indexDir = Path.of(indexRoot.trim()).resolve(dataset.lightragDir()).resolve("index");
        if (!Files.isDirectory(indexDir)) {
            missing.add("LIGHTRAG_INDEX_ROOT 下缺少数据集 " + dataset.apiName()
                    + " 的 LightRAG 索引（" + dataset.lightragDir() + "/index）");
            return;
        }
        if (needLight) {
            List<String> absent = new ArrayList<>();
            for (String name : LOCAL_INDEX_FILES) {
                if (!Files.isRegularFile(indexDir.resolve(name))) {
                    absent.add(name);
                }
            }
            if (!absent.isEmpty()) {
                missing.add("数据集 " + dataset.apiName()
                        + " 的 LightRAG local 索引文件不完整：缺少 " + String.join("、", absent));
            }
        }
    }

    private void checkLinear(
            LinkedHashSet<String> missing, RagProperties.Mcp mcp, DatasetCatalog.DatasetEntry dataset) {
        checkExecutable(missing, mcp.getPython(), "MCP_PYTHON");
        checkExecutable(missing, mcp.getLinearragPython(), "LINEARRAG_PYTHON");
        String root = mcp.getLinearragRoot();
        if (isBlank(root)) {
            missing.add("LINEARRAG_ROOT");
        } else {
            Path rootPath = Path.of(root.trim());
            if (!Files.isDirectory(rootPath)) {
                missing.add("LINEARRAG_ROOT（目录不存在）");
            } else {
                Path ner = rootPath.resolve("import").resolve(dataset.linearName()).resolve("ner_results.json");
                if (!Files.isRegularFile(ner)) {
                    missing.add("LINEARRAG_ROOT 下缺少数据集 " + dataset.apiName()
                            + " 的 LinearRAG 索引（import/" + dataset.linearName() + "/ner_results.json）");
                }
            }
        }
        Path script = resolveScript(mcp, mcp.getLinear().getScript(), "linearrag.py");
        if (script != null
                && Files.isRegularFile(script)
                && "linearrag.py".equalsIgnoreCase(script.getFileName().toString())) {
            Path worker = script.resolveSibling("linearrag_worker.py");
            if (!Files.isRegularFile(worker)) {
                missing.add("MCP 脚本缺失：linearrag_worker.py（需与 linearrag.py 位于同一目录）");
            }
        }
    }

    private void checkScript(
            LinkedHashSet<String> missing, RagProperties.Mcp mcp, String override, String defaultFileName) {
        Path script = resolveScript(mcp, override, defaultFileName);
        if (script == null || !Files.isRegularFile(script)) {
            missing.add("MCP 脚本缺失：" + defaultFileName);
        }
    }

    private static Path resolveScript(RagProperties.Mcp mcp, String override, String defaultFileName) {
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim()).toAbsolutePath().normalize();
        }
        if (isBlank(mcp.getScriptsDir())) {
            return null;
        }
        return Path.of(mcp.getScriptsDir().trim()).toAbsolutePath().normalize().resolve(defaultFileName);
    }

    private static void checkExecutable(LinkedHashSet<String> missing, String value, String name) {
        if (isBlank(value)) {
            missing.add(name);
            return;
        }
        String text = value.trim();
        if (text.contains("/") || text.contains("\\")) {
            try {
                if (!Files.isRegularFile(Path.of(text))) {
                    missing.add(name + "（可执行文件不存在）");
                }
            } catch (RuntimeException e) {
                missing.add(name + "（路径无效）");
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}