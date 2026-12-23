package com.agentic.rag.demo;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import java.util.List;

/** Fixed simulated evidence for the demo profile. Short deterministic fixtures only. */
public final class DemoFixtures {

    public static final String STAGE_ONE_QUERY = "演示第一阶段问题";
    public static final String STAGE_TWO_QUERY = "演示第二阶段问题";
    public static final String DEFAULT_QUERY = "演示跨文档问题";
    public static final String INSUFFICIENT_QUERY = "演示证据不足问题";
    public static final String DEPENDENCY_FAILURE_QUERY = "演示依赖故障问题";
    public static final String INVALID_CITATION_QUERY = "演示引用错误问题";

    private DemoFixtures() {}

    public static List<Evidence> evidence(
            Stage stage, DemoScenario scenario, DatasetCatalog.DatasetEntry dataset) {
        String prefix = dataset.apiName() + "/demo/";
        return switch (scenario) {
            case STAGE_ONE -> stage == Stage.DENSE
                    ? List.of(
                            new Evidence(
                                    "dense:demo-stage1-d1",
                                    "【模拟数据】蓝鲸是现存体型最大的动物，也是演示第一阶段问题的直接答案。",
                                    "demo-stage1-d1",
                                    prefix + "dense-stage1-doc",
                                    Stage.DENSE,
                                    "1"))
                    : List.of();
            case STAGE_TWO -> switch (stage) {
                case DENSE -> List.of(
                        new Evidence(
                                "dense:demo-stage2-d1",
                                "【模拟数据】《月光奏鸣曲》的作曲家资料与演示第二阶段问题有关，但本片段未给出作曲家姓名。",
                                "demo-stage2-d1",
                                prefix + "dense-stage2-doc",
                                Stage.DENSE,
                                "1"));
                case LINEAR -> List.of(
                        new Evidence(
                                "linear:demo-stage2-l1",
                                "【模拟数据】路德维希·范·贝多芬创作了《月光奏鸣曲》，这是演示第二阶段问题的答案。",
                                "demo-stage2-l1",
                                prefix + "linear-stage2-doc#chunk=0",
                                Stage.LINEAR,
                                "0"));
                case LIGHT -> List.of();
            };
            case INSUFFICIENT -> switch (stage) {
                case DENSE -> List.of(
                        new Evidence(
                                "dense:demo-insufficient-d1",
                                "【模拟数据】该片段与演示证据不足问题无关，没有包含可用的事实。",
                                "demo-insufficient-d1",
                                prefix + "dense-insufficient-doc",
                                Stage.DENSE,
                                "1"));
                case LINEAR -> List.of(
                        new Evidence(
                                "linear:demo-insufficient-l1",
                                "【模拟数据】另一条无关片段，仍无法回答演示证据不足问题。",
                                "demo-insufficient-l1",
                                prefix + "linear-insufficient-doc#chunk=0",
                                Stage.LINEAR,
                                "0"));
                case LIGHT -> List.of(
                        new Evidence(
                                "light:demo-insufficient-g1",
                                "【模拟数据】第三阶段仍没有可用于演示证据不足问题的关键事实。",
                                "demo-insufficient-g1",
                                prefix + "light-insufficient-doc#chunk=0",
                                Stage.LIGHT,
                                "0"));
            };
            case DEPENDENCY_FAILURE -> stage == Stage.LINEAR
                    ? List.of(
                            new Evidence(
                                    "linear:demo-failure-l1",
                                    "【模拟数据】LinearRAG 在演示依赖故障问题中返回了片段，但判定模型响应非法。",
                                    "demo-failure-l1",
                                    prefix + "linear-failure-doc#chunk=0",
                                    Stage.LINEAR,
                                    "0"))
                    : List.of();
            case INVALID_CITATION -> stage == Stage.DENSE
                    ? List.of(
                            new Evidence(
                                    "dense:demo-citation-d1",
                                    "【模拟数据】演示引用错误问题：乔治五世出生于 1865 年。",
                                    "demo-citation-d1",
                                    prefix + "dense-citation-doc",
                                    Stage.DENSE,
                                    "1"))
                    : List.of();
            case DEFAULT -> switch (stage) {
                case DENSE -> List.of(
                        new Evidence(
                                "dense:demo-d1",
                                "【模拟数据】《星港档案》记载：1925 年生日授勋名单由国王乔治五世批准，这是演示跨文档问题的背景材料。",
                                "demo-d1",
                                prefix + "dense-doc",
                                Stage.DENSE,
                                "1"));
                case LINEAR -> List.of(
                        new Evidence(
                                "linear:demo-l1",
                                "【模拟数据】乔治五世出生于 1865 年 6 月 3 日，此生平资料与演示跨文档问题相关。",
                                "demo-l1",
                                prefix + "linear-doc#chunk=0",
                                Stage.LINEAR,
                                "0"));
                case LIGHT -> List.of(
                        new Evidence(
                                "light:demo-g1",
                                "【模拟数据】LightRAG local 证据：乔治五世于 1865 年出生，并于 1925 年批准生日授勋名单（演示跨文档问题）。",
                                "demo-g1",
                                prefix + "light-doc#chunk=0",
                                Stage.LIGHT,
                                "0"));
            };
        };
    }
}