package app.tessilla.assistant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stands in for Claude Code in tests: it talks its JSON, one message per line. To a message it
 * answers that it wants to run a command, asks for permission, and says what the user decided.
 * "esci" makes it end with an error, "accedi" answers that nobody signed in, and "scegli" asks two
 * questions with options and says what the user chose.
 */
public final class FakeClaude {

  private static final String SCRIPT = """
      printf '%s\\n' '{"type":"system","subtype":"init","model":"claude-test","session_id":"s-1"}'
      while IFS= read -r line; do
        # Signed in once it is started again.
        if [ "$1" != "--resume" ] && printf '%s' "$line" | grep -q '"content":"accedi"'; then
          printf '%s\\n' '{"type":"assistant","error":"authentication_failed","is_api_error_message":true,"session_id":"s-1","message":{"content":[{"type":"text","text":"Not logged in · Please run /login"}]}}'
          printf '%s\\n' '{"type":"result","subtype":"success","is_error":true,"result":"Not logged in · Please run /login","session_id":"s-1"}'
          continue
        fi
        case "$line" in
          *'"content":"scegli"'*)
            printf '%s\\n' '{"type":"assistant","message":{"content":[{"type":"tool_use","id":"q1","name":"AskUserQuestion","input":{}}]}}'
            printf '%s\\n' '{"type":"control_request","request_id":"r2","request":{"subtype":"can_use_tool","tool_name":"AskUserQuestion","input":{"questions":[{"question":"Cosa salvo?","header":"Backup","multiSelect":false,"options":[{"label":"Database","description":"Solo il dump di MySQL"},{"label":"Tutto","description":"Database e file del sito"}]},{"question":"Dove?","header":"Posto","multiSelect":true,"options":[{"label":"S3"},{"label":"Locale"}]}]},"tool_use_id":"q1"}}'
            ;;
          *'"answers"'*)
            answers=$(printf '%s' "$line" | grep -o '"answers":{[^}]*}' | tr -d '"')
            printf '{"type":"assistant","message":{"content":[{"type":"text","text":"Scelto %s"}]}}\\n' "$answers"
            printf '%s\\n' '{"type":"result","subtype":"success","is_error":false,"result":"ok","session_id":"s-1"}'
            ;;
          *'"content":"esci"'*)
            echo "qualcosa non va" >&2
            exit 3
            ;;
          *'"type":"user"'*)
            printf '%s\\n' '{"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Controllo "}}}'
            printf '%s\\n' '{"type":"assistant","message":{"content":[{"type":"text","text":"Controllo lo spazio."}]}}'
            printf '%s\\n' '{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t1","name":"mcp__tessilla__run_command","input":{"connection":"c1","command":"df -h"}}]}}'
            printf '%s\\n' '{"type":"assistant","parent_tool_use_id":"x","message":{"content":[{"type":"text","text":"di un agente"}]}}'
            printf '%s\\n' '{"type":"control_request","request_id":"r1","request":{"subtype":"can_use_tool","tool_name":"mcp__tessilla__run_command","input":{"connection":"c1","command":"df -h"},"description":"Spazio su disco","permission_suggestions":[{"type":"addRules","rules":[{"toolName":"mcp__tessilla__run_command"}],"behavior":"allow","destination":"session"}],"tool_use_id":"t1"}}'
            ;;
          *'"type":"control_response"'*)
            decision=$(printf '%s' "$line" | grep -o '"behavior":"[a-z]*"' | head -1 | cut -d'"' -f4)
            remember=$(printf '%s' "$line" | grep -c updatedPermissions)
            printf '%s\\n' '{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t1","content":[{"type":"text","text":"/dev/sda1 89%"}],"is_error":false}]}}'
            printf '{"type":"assistant","message":{"content":[{"type":"text","text":"**Fatto**: %s %s"}]}}\\n' "$decision" "$remember"
            printf '%s\\n' '{"type":"result","subtype":"success","is_error":false,"result":"ok","session_id":"s-1"}'
            ;;
        esac
      done
      """;

  private final Path script;
  /**
   * The arguments that each start added, to resume a conversation.
   */
  public final List<List<String>> starts = new CopyOnWriteArrayList<>();

  public FakeClaude(Path directory) throws IOException {
    script = directory.resolve("fake-claude.sh");
    Files.writeString(script, SCRIPT);
  }

  public ClaudeChat.Launcher launcher() {
    return resume -> {
      starts.add(List.copyOf(resume));
      var command = new ArrayList<>(List.of("/bin/sh", script.toString()));
      command.addAll(resume);
      return new ProcessBuilder(command).start();
    };
  }
}
