package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JournalMsgCodec 单元测试
 *
 * <p>消息 ⇄ 日志 JSON 的往返要保住 SDK 自带的类型信息（内容块子类型），否则读回来的消息不能当模型输入重放。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class JournalMsgCodecTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void textToolUseAndToolResultBlocksSurviveTheRoundTrip() {
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 1000);
        List<Msg> messages = List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent("你是助手").build(),
                Msg.builder().role(MsgRole.USER).id("u1").name("alice").textContent("查天气").build(),
                Msg.builder().role(MsgRole.ASSISTANT).id("a1")
                        .content(new ToolUseBlock("call_1", "weather", Map.of("city", "上海"))).build(),
                Msg.builder().role(MsgRole.TOOL).name("weather")
                        .content(new ToolResultBlock("call_1", "weather",
                                List.<ContentBlock>of(TextBlock.builder().text("晴").build())))
                        .build());

        ArrayNode json = codec.toJson(messages);
        List<Msg> restored = codec.fromJson(json);

        assertThat(restored).hasSize(4);
        assertThat(restored).extracting(Msg::getRole).containsExactly(
                MsgRole.SYSTEM, MsgRole.USER, MsgRole.ASSISTANT, MsgRole.TOOL);
        assertThat(restored.get(1).getId()).isEqualTo("u1");
        assertThat(restored.get(1).getName()).isEqualTo("alice");
        assertThat(restored.get(1).getTextContent()).isEqualTo("查天气");
        ToolUseBlock toolUse = restored.get(2).getContentBlocks(ToolUseBlock.class).get(0);
        assertThat(toolUse.getId()).isEqualTo("call_1");
        assertThat(toolUse.getName()).isEqualTo("weather");
        assertThat(toolUse.getInput()).containsEntry("city", "上海");
        ToolResultBlock result = restored.get(3).getContentBlocks(ToolResultBlock.class).get(0);
        assertThat(result.getId()).isEqualTo("call_1");
        assertThat(result.getName()).isEqualTo("weather");
        assertThat(result.getOutput().get(0) instanceof TextBlock).isTrue();
        assertThat(((TextBlock) result.getOutput().get(0)).getText()).isEqualTo("晴");
    }

    @Test
    void jsonCarriesTheSdkTypeInfoSoItIsReplayable() {
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 1000);

        JsonNode json = codec.toJson(List.of(
                Msg.builder().role(MsgRole.ASSISTANT)
                        .content(new ToolUseBlock("call_9", "sendEmail", Map.of("to", "a@b.c"))).build()));

        assertThat(json.get(0).get("role").asText()).isEqualTo("ASSISTANT");
        JsonNode block = json.get(0).get("blocks").get(0);
        assertThat(block.get("type").asText()).isNotBlank();
        assertThat(block.get("name").asText()).isEqualTo("sendEmail");
    }

    @Test
    void toolResultStateIsPreserved() {
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 1000);
        ToolResultBlock denied = new ToolResultBlock("call_1", "tool", null, null, ToolResultState.DENIED);

        List<Msg> restored = codec.fromJson(codec.toJson(List.of(
                Msg.builder().role(MsgRole.TOOL).name("tool").content(denied).build())));

        assertThat(restored.get(0).getContentBlocks(ToolResultBlock.class).get(0).getState())
                .isEqualTo(ToolResultState.DENIED);
    }

    @Test
    void oversizedStringsBecomeMarkedPrefixesAndMarkedBlocksAreSkippedOnRead() {
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 50);
        String huge = "x".repeat(500);

        ArrayNode json = codec.toJson(List.of(
                Msg.builder().role(MsgRole.USER).textContent("开头").build(),
                Msg.builder().role(MsgRole.TOOL).name("tool").content(new ToolResultBlock("call_1", "tool",
                        List.<ContentBlock>of(TextBlock.builder().text(huge).build()))).build()));

        JsonNode marked = json.get(1).get("blocks").get(0);
        assertThat(marked.has("output")).isTrue();
        String serialized = marked.toString();
        assertThat(serialized).contains(JournalMsgCodec.TRUNCATED);
        assertThat(serialized.length()).isLessThan(huge.length());

        List<Msg> restored = codec.fromJson(json);
        assertThat(restored.get(0).getTextContent()).isEqualTo("开头");
        // 带标记的块整块不重放：一条消息的块全没了就留一行说明
        assertThat(restored.get(1).getContentBlocks(ToolResultBlock.class)).isEmpty();
        assertThat(restored.get(1).getTextContent()).isNotBlank();
    }

    @Test
    void hashIsStableAndSensitiveToContent() {
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 1000);
        ArrayNode a = codec.toJson(List.of(Msg.builder().role(MsgRole.USER).textContent("同一个问题").build()));
        ArrayNode b = codec.toJson(List.of(Msg.builder().role(MsgRole.USER).textContent("同一个问题").build()));
        ArrayNode c = codec.toJson(List.of(Msg.builder().role(MsgRole.USER).textContent("另一个问题").build()));

        assertThat(codec.hash((com.fasterxml.jackson.databind.node.ObjectNode) a.get(0)))
                .isEqualTo(codec.hash((com.fasterxml.jackson.databind.node.ObjectNode) b.get(0)))
                .hasSize(64);
        assertThat(codec.hash((com.fasterxml.jackson.databind.node.ObjectNode) c.get(0)))
                .isNotEqualTo(codec.hash((com.fasterxml.jackson.databind.node.ObjectNode) a.get(0)));
    }

    @Test
    void nonArrayInputReadsBackAsEmpty() {
        JournalMsgCodec codec = new JournalMsgCodec(mapper, 1000);

        assertThat(codec.fromJson(null)).isEmpty();
        assertThat(codec.fromJson(mapper.createObjectNode())).isEmpty();
    }
}
