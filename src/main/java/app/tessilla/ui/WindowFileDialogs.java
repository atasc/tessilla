package app.tessilla.ui;

import app.tessilla.files.BatchRename;
import app.tessilla.files.LocalPrograms.Printers;
import app.tessilla.files.Places.Favorites;
import app.tessilla.files.RemoteFile;
import app.tessilla.files.Transfer.Conflict;
import app.tessilla.files.WebSite;
import app.tessilla.storage.LastFolder;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static app.tessilla.i18n.Texts.tr;
import static app.tessilla.ui.Forms.wrapped;

/**
 * Asks with the windows of the desktop. The safe answer is always the default one.
 */
public final class WindowFileDialogs implements FileDialogs {

  /**
   * Where the explanations go to the next line: nothing else bounds them in these dialogs.
   */
  private static final double TEXT_WIDTH = 520;

  private final Supplier<Stage> owner;
  private final Themes themes;
  private final LastFolder lastFolder;

  /**
   * Remembers the last folder only while Tessilla runs.
   */
  public WindowFileDialogs(Supplier<Stage> owner, Themes themes) {
    this(owner, themes, new LastFolder(null));
  }

  /**
   * @param owner      window in use, which changes when a terminal moves to another one
   * @param lastFolder where the user last saved, opened or chose something, where the next dialog opens
   */
  public WindowFileDialogs(Supplier<Stage> owner, Themes themes, LastFolder lastFolder) {
    this.owner = owner;
    this.themes = themes;
    this.lastFolder = lastFolder;
  }

  @Override
  public List<Path> chooseFiles() {
    var chooser = new FileChooser();
    chooser.setTitle(tr("windowFileDialogs.chooseFiles"));
    lastFolder.last().ifPresent(folder -> chooser.setInitialDirectory(folder.toFile()));
    var files = chooser.showOpenMultipleDialog(owner.get());
    if (files == null || files.isEmpty()) {
      return List.of();
    }
    var chosen = files.stream().map(File::toPath).toList();
    lastFolder.rememberFile(chosen.getFirst());
    return chosen;
  }

  @Override
  public Optional<Path> chooseFolder(String title) {
    var chooser = new DirectoryChooser();
    chooser.setTitle(title);
    lastFolder.last().ifPresent(folder -> chooser.setInitialDirectory(folder.toFile()));
    var chosen = Optional.ofNullable(chooser.showDialog(owner.get())).map(File::toPath);
    chosen.ifPresent(lastFolder::rememberFolder);
    return chosen;
  }

  @Override
  public Optional<Path> chooseSaveFile(String name) {
    var chooser = new FileChooser();
    chooser.setTitle(tr("windowFileDialogs.saveCopy"));
    chooser.setInitialFileName(name);
    lastFolder.last().ifPresent(folder -> chooser.setInitialDirectory(folder.toFile()));
    var chosen = Optional.ofNullable(chooser.showSaveDialog(owner.get())).map(File::toPath);
    chosen.ifPresent(lastFolder::rememberFile);
    return chosen;
  }

  @Override
  public Optional<Path> chooseOutputFile(String name) {
    var chooser = new FileChooser();
    chooser.setTitle(tr("windowFileDialogs.saveOutput"));
    chooser.setInitialFileName(name);
    chooser.getExtensionFilters().addAll(
        new FileChooser.ExtensionFilter(tr("windowFileDialogs.textFiles"), "*.txt", "*.log"),
        new FileChooser.ExtensionFilter(tr("windowFileDialogs.allFiles"), "*"));
    lastFolder.last().ifPresent(folder -> chooser.setInitialDirectory(folder.toFile()));
    var chosen = Optional.ofNullable(chooser.showSaveDialog(owner.get())).map(File::toPath);
    chosen.ifPresent(lastFolder::rememberFile);
    return chosen;
  }

  @Override
  public Optional<AttributeChange> askAttributes(List<RemoteFile> files) {
    var form = new AttributeForm(files);
    var problem = Messages.message(new Label(), Messages.Kind.ERROR);
    var accept = new ButtonType(tr("windowFileDialogs.change"), ButtonBar.ButtonData.OK_DONE);
    var dialog = new Dialog<AttributeChange>();
    dialog.initOwner(owner.get());
    var pane = dialog.getDialogPane();
    themes.install(pane.getScene());
    dialog.setTitle("Tessilla");
    dialog.setHeaderText(files.size() == 1 ? files.getFirst().label()
        : tr("windowFileDialogs.items", files.size()));
    pane.setContent(new VBox(10, form, problem));
    pane.getButtonTypes().setAll(accept, new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
    pane.lookupButton(accept).addEventFilter(ActionEvent.ACTION, event -> {
      try {
        form.toChange();
      } catch (IllegalArgumentException e) {
        problem.setText(e.getMessage());
        event.consume();
      }
    });
    dialog.setResultConverter(type -> type == accept ? form.toChange() : null);
    return dialog.showAndWait();
  }

  @Override
  public Optional<String> editFavorites(Favorites current, boolean local, String here, SaveFavorites save) {
    var editor = new FavoritesEditor(current, local, here);
    var open = new ButtonType(tr("windowFileDialogs.saveAndOpen"), ButtonBar.ButtonData.OTHER);
    var accept = new ButtonType(tr("common.save"), ButtonBar.ButtonData.OK_DONE);
    var dialog = new Dialog<String>();
    dialog.initOwner(owner.get());
    var pane = dialog.getDialogPane();
    themes.install(pane.getScene());
    dialog.setTitle(tr("windowFileDialogs.favorites"));
    dialog.setHeaderText(local ? tr("windowFileDialogs.localFavorites")
        : tr("windowFileDialogs.remoteFavorites"));
    dialog.setResizable(true);
    pane.setContent(editor);
    pane.getButtonTypes().setAll(open, accept,
        new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
    for (var type : List.of(open, accept)) {
      pane.lookupButton(type).addEventFilter(ActionEvent.ACTION, event -> {
        try {
          save.save(editor.toFavorites());
        } catch (IOException e) {
          editor.showProblem(tr("windowFileDialogs.favoritesNotSaved", e.getMessage()));
          event.consume();
        }
      });
    }
    var openButton = (Button) pane.lookupButton(open);
    Runnable update = () -> openButton.setDisable(editor.selected().isEmpty());
    editor.setOnSelection(update);
    editor.setOnOpen(openButton::fire);
    update.run();
    dialog.setOnShown(_ -> editor.focusFirst());
    dialog.setResultConverter(type -> type == open ? editor.selected().orElse(null) : null);
    return dialog.showAndWait();
  }

  @Override
  public Optional<String> askName(String title, String current) {
    var dialog = new TextInputDialog(current);
    dialog.initOwner(owner.get());
    themes.install(dialog.getDialogPane().getScene());
    dialog.setTitle("Tessilla");
    dialog.setHeaderText(title);
    dialog.setContentText(tr("windowFileDialogs.name"));
    return dialog.showAndWait().filter(name -> !name.isEmpty());
  }

  @Override
  public Optional<String> askText(String title, String explanation, String initial) {
    var field = new TextField(initial);
    field.setPrefColumnCount(42);
    var dialog = form(title, tr("common.ok"), new VBox(10, wrapped(explanation, TEXT_WIDTH), field), field::getText);
    ((Button) accept(dialog)).disableProperty().bind(field.textProperty().map(String::isBlank));
    dialog.setOnShown(_ -> {
      field.requestFocus();
      // What usually changes is the name, and not its folder.
      field.selectRange(initial.lastIndexOf('/') + 1, initial.length());
    });
    return dialog.showAndWait().map(String::strip);
  }

  @Override
  public Optional<BatchRename> askRenames(List<String> names, Collection<String> all) {
    var form = new RenameForm(names, all);
    var dialog = form(tr("windowFileDialogs.renameTitle"), tr("windowFileDialogs.rename"), form, form::toRule);
    ((Button) accept(dialog)).disableProperty().bind(form.valid().not());
    return dialog.showAndWait();
  }

  @Override
  public Optional<WebSite> askWebSite(Optional<WebSite> last) {
    var folder = new TextField(last.map(WebSite::folder).orElse("/var/www/html"));
    var address = new TextField(last.map(WebSite::address).orElse("https://"));
    address.setPrefColumnCount(32);
    var problem = Messages.message(new Label(), Messages.Kind.ERROR);
    var fields = new GridPane(12, 6);
    fields.addRow(0, new Label(tr("windowFileDialogs.siteFolder")), folder);
    fields.addRow(1, new Label(tr("windowFileDialogs.siteAddress")), address);
    var dialog = form(tr("windowFileDialogs.webUrls"), tr("windowFileDialogs.generate"),
        new VBox(10, fields, problem), () -> WebSite.parse(folder.getText(), address.getText()));
    accept(dialog).addEventFilter(ActionEvent.ACTION, event -> {
      try {
        WebSite.parse(folder.getText(), address.getText());
      } catch (IllegalArgumentException e) {
        problem.setText(e.getMessage());
        event.consume();
      }
    });
    return dialog.showAndWait();
  }

  @Override
  public Optional<String> askPrinter(String question, Printers printers) {
    var choice = new ChoiceBox<String>();
    choice.getItems().setAll(printers.names());
    choice.setValue(printers.usual().isEmpty() ? null : printers.usual());
    var dialog = form(tr("windowFileDialogs.print"), tr("windowFileDialogs.print"),
        new VBox(10, wrapped(question, TEXT_WIDTH), choice), choice::getValue);
    var accept = (Button) accept(dialog);
    accept.disableProperty().bind(choice.valueProperty().isNull());
    accept.setDefaultButton(false);
    return dialog.showAndWait();
  }

  /**
   * The times offered for a link, as the user reads them.
   */
  static final List<java.time.Duration> LINK_TIMES = List.of(java.time.Duration.ofHours(1),
      java.time.Duration.ofDays(1), java.time.Duration.ofDays(7));

  @Override
  public Optional<java.time.Duration> askLinkTime(java.time.Duration longest) {
    var choice = new ChoiceBox<java.time.Duration>();
    choice.getItems().setAll(LINK_TIMES.stream().filter(time -> time.compareTo(longest) <= 0).toList());
    choice.setConverter(new javafx.util.StringConverter<>() {
      @Override
      public String toString(java.time.Duration time) {
        return time == null ? "" : linkTime(time);
      }

      @Override
      public java.time.Duration fromString(String text) {
        throw new UnsupportedOperationException();
      }
    });
    // A day: enough to send it, not so long that it is forgotten.
    choice.setValue(choice.getItems().contains(java.time.Duration.ofDays(1)) ? java.time.Duration.ofDays(1)
        : choice.getItems().isEmpty() ? null : choice.getItems().getFirst());
    var dialog = form(tr("windowFileDialogs.link"), tr("windowFileDialogs.makeLink"),
        new VBox(10, wrapped(tr("windowFileDialogs.linkHelp"), TEXT_WIDTH), choice), choice::getValue);
    ((Button) accept(dialog)).disableProperty().bind(choice.valueProperty().isNull());
    return dialog.showAndWait();
  }

  static String linkTime(java.time.Duration time) {
    if (time.toDays() >= 1) {
      return time.toDays() == 1 ? tr("windowFileDialogs.day") : tr("windowFileDialogs.days", time.toDays());
    }
    return time.toHours() == 1 ? tr("windowFileDialogs.hour") : tr("windowFileDialogs.hours", time.toHours());
  }

  @Override
  public void showText(String title, String text) {
    var area = new TextArea(text);
    area.setEditable(false);
    area.setPrefSize(640, 180);
    var copy = new ButtonType(tr("windowFileDialogs.copy"), ButtonBar.ButtonData.OTHER);
    var dialog = new Dialog<ButtonType>();
    dialog.initOwner(owner.get());
    var pane = dialog.getDialogPane();
    themes.install(pane.getScene());
    dialog.setTitle("Tessilla");
    dialog.setHeaderText(title);
    dialog.setResizable(true);
    pane.setContent(area);
    pane.getButtonTypes().setAll(copy, new ButtonType(tr("common.close"), ButtonBar.ButtonData.CANCEL_CLOSE));
    pane.lookupButton(copy).addEventFilter(ActionEvent.ACTION, event -> {
      ClipboardFiles.put(text);
      event.consume();
    });
    dialog.showAndWait();
  }

  private <T> Dialog<T> form(String title, String action, Node content, Supplier<T> result) {
    var accept = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
    var dialog = new Dialog<T>();
    dialog.initOwner(owner.get());
    var pane = dialog.getDialogPane();
    themes.install(pane.getScene());
    dialog.setTitle("Tessilla");
    dialog.setHeaderText(title);
    dialog.setResizable(true);
    pane.setContent(content);
    pane.getButtonTypes().setAll(accept, new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
    dialog.setResultConverter(type -> type == accept ? result.get() : null);
    return dialog;
  }

  private static Node accept(Dialog<?> dialog) {
    return dialog.getDialogPane().lookupButton(dialog.getDialogPane().getButtonTypes().getFirst());
  }

  @Override
  public boolean confirm(String question, String action) {
    var accept = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
    return ask(question, accept).filter(accept::equals).isPresent();
  }

  @Override
  public Optional<Conflict> askConflict(String message) {
    var replace = new ButtonType(tr("windowFileDialogs.replace"), ButtonBar.ButtonData.OTHER);
    var skip = new ButtonType(tr("windowFileDialogs.skip"), ButtonBar.ButtonData.OTHER);
    return ask(message, replace, skip)
        .filter(answer -> answer == replace || answer == skip)
        .map(answer -> answer == replace ? Conflict.REPLACE : Conflict.SKIP);
  }

  private Optional<ButtonType> ask(String text, ButtonType... choices) {
    var cancel = new ButtonType(tr("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
    var alert = new Alert(Alert.AlertType.CONFIRMATION, text, choices);
    alert.getButtonTypes().add(cancel);
    alert.initOwner(owner.get());
    themes.install(alert.getDialogPane().getScene());
    alert.setTitle("Tessilla");
    alert.setHeaderText(null);
    alert.setResizable(true);
    for (var type : alert.getButtonTypes()) {
      ((Button) alert.getDialogPane().lookupButton(type)).setDefaultButton(type == cancel);
    }
    return alert.showAndWait();
  }
}
