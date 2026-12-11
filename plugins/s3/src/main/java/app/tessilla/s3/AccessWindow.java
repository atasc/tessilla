package app.tessilla.s3;

import app.tessilla.plugin.api.Dialogs;
import app.tessilla.plugin.api.FileItem;
import app.tessilla.s3.Acl.Grantee;
import app.tessilla.s3.Acl.Permission;
import app.tessilla.s3.S3Connection.Place;
import javafx.application.Platform;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static app.tessilla.s3.Strings.tr;

/**
 * Who can use buckets and files: a row for each grantee, a box for each permission.
 */
final class AccessWindow {

  /**
   * A source of clients, each closed after use.
   */
  interface Clients {
    S3Client open() throws IOException;
  }

  private final Stage stage = new Stage();
  private final List<FileItem> items;
  private final Clients clients;
  private final Dialogs dialogs;
  private final boolean anyBucket;
  private final boolean anyFolder;
  private final GridPane grid = new GridPane();
  private final Label status = new Label();
  private final Label warning = new Label();
  private final CheckBox contents = new CheckBox(tr("access.contents"));
  private final Button apply = new Button(tr("access.apply"));
  private final Button makePublic = new Button(tr("access.makePublic"));
  private final Button makePrivate = new Button(tr("access.makePrivate"));
  private final Button close = new Button(tr("access.close"));
  private final Map<Grantee, Map<Permission, CheckBox>> boxes = new LinkedHashMap<>();
  private final AtomicBoolean stopped = new AtomicBoolean();
  private Grantee owner;
  private boolean running;

  AccessWindow(Window owner, List<FileItem> items, Clients clients, Dialogs dialogs) {
    this.items = List.copyOf(items);
    this.clients = clients;
    this.dialogs = dialogs;
    anyBucket = items.stream().anyMatch(item -> Place.of(item.path()).bucketOnly());
    anyFolder = items.stream().anyMatch(item -> item.folder() && !Place.of(item.path()).bucketOnly());
    if (owner != null) {
      stage.initOwner(owner);
    }
    stage.setTitle(tr("access.title"));
    stage.setScene(dialogs.style(new Scene(content(), 720, Region.USE_COMPUTED_SIZE)));
    stage.setOnHidden(_ -> stopped.set(true));
  }

  void show() {
    stage.show();
    load();
  }

  Stage stage() {
    return stage;
  }

  private VBox content() {
    var title = new Label(items.size() == 1 ? tr("access.titleOne", items.getFirst().name())
        : tr("access.titleMany", items.size()));
    title.setStyle("-fx-font-size: 1.2em; -fx-font-weight: bold;");
    var where = new Label(items.size() == 1 ? items.getFirst().path() : "");
    where.setStyle("-fx-opacity: 0.7;");
    var notes = new VBox(4);
    if (anyFolder) {
      notes.getChildren().add(wrapped(tr("access.folders")));
    }
    if (items.size() > 1) {
      notes.getChildren().add(wrapped(tr("access.many")));
    }
    warning.getStyleClass().addAll("message", "message-warning");
    warning.setWrapText(true);
    warning.setMinHeight(Region.USE_PREF_SIZE);
    warning.setMaxWidth(Double.MAX_VALUE);
    hideWhenEmpty(warning);
    status.setWrapText(true);
    status.setId("s3-access-status");
    grid.setHgap(18);
    grid.setVgap(10);
    grid.setPadding(new Insets(6, 0, 6, 0));
    grid.setId("s3-access-grid");
    contents.setVisible(anyBucket);
    contents.setManaged(anyBucket);
    makePublic.setOnAction(_ -> setPublic(true));
    makePrivate.setOnAction(_ -> setPublic(false));
    makePublic.setTooltip(new Tooltip(tr("access.makePublicHelp")));
    makePrivate.setTooltip(new Tooltip(tr("access.makePrivateHelp")));
    apply.setDefaultButton(true);
    apply.setOnAction(_ -> applyChanges());
    close.setCancelButton(true);
    close.setOnAction(_ -> {
      if (running) {
        stopped.set(true);
      } else {
        stage.close();
      }
    });
    var quick = new HBox(8, makePublic, makePrivate);
    var spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    var buttons = new HBox(8, status, spacer, close, apply);
    buttons.setAlignment(Pos.CENTER_RIGHT);
    HBox.setHgrow(status, Priority.SOMETIMES);
    setEditable(false);
    var root = new VBox(10, new VBox(2, title, where), notes, warning, grid, quick, contents, buttons);
    root.setPadding(new Insets(16));
    return root;
  }

  private static Label wrapped(String text) {
    var label = new Label(text);
    label.setWrapText(true);
    label.setMinHeight(Region.USE_PREF_SIZE);
    return label;
  }

  private static void hideWhenEmpty(Label label) {
    label.visibleProperty().bind(label.textProperty().isNotEmpty());
    label.managedProperty().bind(label.visibleProperty());
  }

  private void load() {
    status.setText(tr("access.reading"));
    Thread.ofVirtual().name("s3-access").start(() -> {
      try (var client = clients.open()) {
        var shown = new S3Access(client).read(items.getFirst());
        Platform.runLater(() -> showAcl(shown));
      } catch (IOException | RuntimeException e) {
        Platform.runLater(() -> status.setText(tr("access.readFailed", message(e))));
      }
    });
  }

  private void showAcl(S3Access.Shown shown) {
    owner = shown.acl().owner();
    var grantees = new ArrayList<Grantee>();
    grantees.add(owner);
    grantees.add(Acl.AUTHENTICATED_USERS);
    grantees.add(Acl.ALL_USERS);
    for (var grantee : shown.acl().grants().keySet()) {
      if (!grantees.contains(grantee)) {
        grantees.add(grantee);
      }
    }
    var permissions = columns();
    grid.getChildren().clear();
    boxes.clear();
    for (int column = 0; column < permissions.size(); column++) {
      var header = new Label(tr("access.permission." + permissions.get(column)));
      header.setStyle("-fx-font-weight: bold;");
      header.setTooltip(new Tooltip(tr("access.permissionHelp." + permissions.get(column))));
      GridPane.setHalignment(header, HPos.CENTER);
      grid.add(header, column + 1, 0);
    }
    for (int row = 0; row < grantees.size(); row++) {
      var grantee = grantees.get(row);
      var name = new Label(label(grantee));
      name.setTooltip(new Tooltip(grantee.id()));
      grid.add(name, 0, row + 1);
      var byPermission = new EnumMap<Permission, CheckBox>(Permission.class);
      for (int column = 0; column < permissions.size(); column++) {
        var permission = permissions.get(column);
        var box = new CheckBox();
        box.setId("s3-access-" + row + "-" + permission);
        box.setSelected(shown.acl().of(grantee).contains(permission));
        box.selectedProperty().addListener((_, _, _) -> update());
        GridPane.setHalignment(box, HPos.CENTER);
        grid.add(box, column + 1, row + 1);
        byPermission.put(permission, box);
      }
      boxes.put(grantee, byPermission);
    }
    status.setText("");
    if (!shown.usesAcls()) {
      warning.setText(tr("access.aclsOff"));
      setEditable(false);
      grid.setDisable(true);
    } else {
      setEditable(true);
      update();
    }
    stage.sizeToScene();
  }

  /**
   * Full control includes the rest: those boxes are then only shown as chosen.
   */
  private void update() {
    for (var row : boxes.values()) {
      var full = row.get(Permission.FULL_CONTROL).isSelected();
      row.forEach((permission, box) -> {
        if (permission != Permission.FULL_CONTROL) {
          box.setDisable(full);
        }
      });
    }
    var wanted = wanted();
    var text = wanted.isPublic() ? tr("access.publicWarning")
        : !wanted.of(Acl.AUTHENTICATED_USERS).isEmpty() ? tr("access.authenticatedWarning") : "";
    if (!text.equals(warning.getText())) {
      warning.setText(text);
      // The window grows and shrinks with the warning, keeping its width.
      Platform.runLater(() -> {
        var width = stage.getWidth();
        stage.sizeToScene();
        if (width > 0) {
          stage.setWidth(width);
        }
      });
    }
  }

  private List<Permission> columns() {
    var permissions = new ArrayList<Permission>();
    permissions.add(Permission.READ);
    if (anyBucket) {
      permissions.add(Permission.WRITE);
    }
    permissions.add(Permission.READ_ACP);
    permissions.add(Permission.WRITE_ACP);
    permissions.add(Permission.FULL_CONTROL);
    return permissions;
  }

  private String label(Grantee grantee) {
    if (grantee.equals(owner)) {
      return tr("access.owner", grantee.name().isEmpty() ? shortId(grantee.id()) : grantee.name());
    }
    if (grantee.equals(Acl.ALL_USERS)) {
      return tr("access.allUsers");
    }
    if (grantee.equals(Acl.AUTHENTICATED_USERS)) {
      return tr("access.authenticatedUsers");
    }
    if (grantee.group()) {
      return grantee.id().substring(grantee.id().lastIndexOf('/') + 1);
    }
    return grantee.name().isEmpty() ? shortId(grantee.id()) : grantee.name();
  }

  private static String shortId(String id) {
    return id.length() > 16 ? id.substring(0, 12) + "…" : id;
  }

  Acl wanted() {
    var grants = new LinkedHashMap<Grantee, Set<Permission>>();
    boxes.forEach((grantee, row) -> {
      var chosen = EnumSet.noneOf(Permission.class);
      if (row.get(Permission.FULL_CONTROL).isSelected()) {
        chosen.add(Permission.FULL_CONTROL);
      } else {
        row.forEach((permission, box) -> {
          if (box.isSelected()) {
            chosen.add(permission);
          }
        });
      }
      grants.put(grantee, chosen);
    });
    return new Acl(owner, grants);
  }

  private void setPublic(boolean open) {
    boxes.forEach((grantee, row) -> row.forEach((permission, box) -> {
      if (grantee.equals(owner)) {
        box.setSelected(permission == Permission.FULL_CONTROL);
      } else if (grantee.equals(Acl.ALL_USERS) && open) {
        box.setSelected(permission == Permission.READ);
      } else {
        box.setSelected(false);
      }
    }));
  }

  private void applyChanges() {
    if (owner == null) {
      return;
    }
    var wanted = wanted();
    if (wanted.of(owner).isEmpty() && !dialogs.confirm(stage, tr("access.confirmOwner"), tr("access.apply"))) {
      return;
    }
    boolean wide = anyFolder || (anyBucket && contents.isSelected());
    if (wanted.isPublic() && wide && !dialogs.confirm(stage, tr("access.confirmPublic"), tr("access.apply"))) {
      return;
    }
    running = true;
    stopped.set(false);
    setEditable(false);
    close.setText(tr("access.stop"));
    status.setText(tr("access.applying", 0));
    boolean withContents = contents.isSelected();
    Thread.ofVirtual().name("s3-access").start(() -> {
      String result;
      try (var client = clients.open()) {
        int done = new S3Access(client).apply(items, wanted, withContents,
            count -> Platform.runLater(() -> {
              if (running) {
                status.setText(tr("access.applying", count));
              }
            }), stopped::get);
        result = tr("access.done", done);
      } catch (IOException | RuntimeException e) {
        result = tr("access.failed", message(e));
      }
      var text = result;
      Platform.runLater(() -> {
        running = false;
        close.setText(tr("access.close"));
        setEditable(true);
        update();
        status.setText(text);
      });
    });
  }

  private void setEditable(boolean editable) {
    apply.setDisable(!editable);
    makePublic.setDisable(!editable);
    makePrivate.setDisable(!editable);
    contents.setDisable(!editable);
    grid.setDisable(!editable);
  }

  private static String message(Exception e) {
    return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
  }
}
