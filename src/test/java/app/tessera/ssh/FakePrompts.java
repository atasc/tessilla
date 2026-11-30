package app.tessera.ssh;

import app.tessera.terminal.UserPrompts;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** Records prompts and answers them. A null answer leaves the prompt open. */
final class FakePrompts implements UserPrompts {

    final List<Prompt> asked = new CopyOnWriteArrayList<>();
    final List<CompletableFuture<Optional<List<String>>>> results = new CopyOnWriteArrayList<>();
    private final Function<Prompt, Optional<List<String>>> answers;

    FakePrompts(Function<Prompt, Optional<List<String>>> answers) {
        this.answers = answers;
    }

    /** Trusts unknown hosts and gives the same answer to every field. */
    static FakePrompts answering(String answer) {
        return new FakePrompts(prompt -> Optional.of(prompt.fields().stream().map(_ -> answer).toList()));
    }

    @Override
    public CompletableFuture<Optional<List<String>>> ask(Prompt prompt) {
        asked.add(prompt);
        var answer = answers.apply(prompt);
        var result = answer == null
                ? new CompletableFuture<Optional<List<String>>>()
                : CompletableFuture.completedFuture(answer);
        results.add(result);
        return result;
    }

    List<String> titles() {
        return asked.stream().map(Prompt::title).toList();
    }
}
