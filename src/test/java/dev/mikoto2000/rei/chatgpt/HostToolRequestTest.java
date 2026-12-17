package dev.mikoto2000.rei.chatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostToolRequestTest {
  static final String REQUEST =
      """
      {"id":0,"method":"item/tool/call","params":{"threadId":"thread","turnId":"turn","callId":"call_1","namespace":null,"tool":"rei_read_source","arguments":{"sourceId":"source-1"}}}
      """;

  @Test
  void originalRpcTypeAndCallAreBound() throws Exception {
    var call = read(REQUEST);
    assertEquals("call_1", call.call());
    var output = PlanAppServerRpcTest.JSON.readTree(call.frame("fixed"));
    assertTrue(output.get("id").isInt());
    assertEquals("fixed", output.at("/result/contentItems/0/text").asText());
    assertNotEquals(call, read(REQUEST.replace(":0", ":\"0\"")));
    assertThrows(RuntimeException.class, () -> call.frame("あ".repeat(30000)));
  }

  private static HostToolRequest read(String text) throws Exception {
    return HostToolRequest.read(PlanAppServerRpcTest.JSON.readTree(text), "thread", "turn");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "thread",
        "turn",
        "missing",
        "args",
        "typed",
        "namespace",
        "other",
        "shell",
        "float",
        "null",
        "negative",
        "extra",
        "path"
      })
  void onlyOneExactReference(String key) {
    var value =
        switch (key) {
          case "thread", "turn" -> REQUEST.replace("\"" + key + "\"", "\"alien\"");
          case "missing" -> REQUEST.replace("callId", "id");
          case "args" -> REQUEST.replace("\"sourceId\"", "\"other\":1,\"sourceId\"");
          case "typed" -> REQUEST.replace("\"call_1\"", "1");
          case "namespace" -> REQUEST.replace("null", "\"host\"");
          case "other" -> REQUEST.replace("source-1", "source-2");
          case "shell" -> REQUEST.replace("rei_read_source", "shell");
          case "float" -> REQUEST.replace(":0", ":1.2");
          case "negative" -> REQUEST.replace(":0", ":-1");
          case "null" -> REQUEST.replace(":0", ":null");
          case "extra" -> REQUEST.replace("\"params\"", "\"error\":{},\"params\"");
          default -> REQUEST.replace("sourceId", "path");
        };
    assertThrows(RuntimeException.class, () -> read(value));
  }
}
