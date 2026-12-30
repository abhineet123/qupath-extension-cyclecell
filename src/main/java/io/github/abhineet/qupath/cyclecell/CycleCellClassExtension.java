package io.github.abhineet.qupath.cyclecell;

import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javafx.event.EventType;

import java.lang.String;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.StringProperty;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextInputDialog;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
// import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
// import javafx.scene.shape.Circle;

import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;

import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.QuPathExtension;
import qupath.lib.gui.prefs.PathPrefs;
import qupath.lib.gui.viewer.QuPathViewer;
import qupath.lib.gui.viewer.tools.PathTool;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjectTools;
import qupath.lib.objects.classes.PathClass;
import qupath.lib.objects.hierarchy.PathObjectHierarchy;
import qupath.lib.common.ColorTools;
import qupath.lib.scripting.QP;

public class CycleCellClassExtension implements QuPathExtension {

    private static final String TAG = "[CycleCellClass] ";

    /** Name the user types to put "unclassified" in the cycle. */
    private static final String NONE_KEYWORD = "None";

    /** Comma-separated class names chosen by the user; empty = all classes. */
    private static final StringProperty classList = PathPrefs.createPersistentPreference("cycleCellClass.classList",
            "");

    /** Image point under the cursor when a pan began; null when not panning. */
    private Point2D panAnchor;
    private QuPathViewer panViewer;

    private boolean installed = false;
    private QuPathGUI qupath;

    @Override
    public String getName() {
        System.out.println(TAG + "getName() called");
        return "Cycle cell class";
    }

    @Override
    public String getDescription() {
        System.out.println(TAG + "getDescription() called");
        return "Adds a toolbar tool: double-click a cell to step it through a user-defined list of classifications";
    }

    @Override
    public void installExtension(QuPathGUI qupath) {
        if (installed) {
            System.out.println(TAG + "installExtension skipped: already installed");
            return;
        }
        installed = true;
        this.qupath = qupath;

        PathTool tool = new CycleClassTool();
        Platform.runLater(() -> {
            // null = no keyboard shortcut
            qupath.getToolManager().installTool(tool, null);

            MenuItem item = new MenuItem("Set classes for cycle tool...");
            item.setOnAction(e -> showClassListDialog());
            qupath.getMenu("Extensions", true).getItems().add(item);
        });
    }

    // ---------------------------------------------------------------
    // User-defined class list
    // ---------------------------------------------------------------
    private void showClassListDialog() {
        TextInputDialog dialog = new TextInputDialog(classList.get());
        dialog.initOwner(qupath.getStage());
        dialog.setTitle("Cycle cell class");
        dialog.setHeaderText(
                "Classes to cycle through, in order, separated by commas.\n"
                        + "Use \"" + NONE_KEYWORD + "\" for unclassified. Leave empty to cycle through all classes.");
        dialog.setContentText("Classes:");
        dialog.getEditor().setPrefColumnCount(40);

        dialog.showAndWait().ifPresent(text -> {
            classList.set(text.trim());

            List<String> unknown = parseNames(text).stream()
                    .filter(name -> !name.equalsIgnoreCase(NONE_KEYWORD))
                    .filter(name -> findClass(name) == null)
                    .toList();
            if (!unknown.isEmpty()) {
                Alert alert = new Alert(Alert.AlertType.WARNING,
                        "These names don't match any class in QuPath's class list and will be skipped:\n"
                                + String.join(", ", unknown));
                alert.initOwner(qupath.getStage());
                alert.setHeaderText(null);
                alert.showAndWait();
            }
        });
    }

    private void showClassListDialogWithExisting() {
        String availableNames = qupath.getAvailablePathClasses().stream()
                .filter(pc -> pc != null && pc != PathClass.NULL_CLASS)
                .map(PathClass::toString)
                .collect(Collectors.joining(", "));

        TextInputDialog dialog = new TextInputDialog(classList.get());
        dialog.initOwner(qupath.getStage());
        dialog.setTitle("Cycle cell class");
        dialog.setHeaderText(
                "Classes to cycle through, in order, separated by commas.\n"
                        + "Use \"" + NONE_KEYWORD + "\" for unclassified. Leave empty to cycle through all classes.\n\n"
                        + "Available: " + availableNames);
        dialog.setContentText("Classes:");
        dialog.getEditor().setPrefColumnCount(40);

        dialog.showAndWait().ifPresent(text -> {
            classList.set(text.trim());

            List<String> unknown = parseNames(text).stream()
                    .filter(name -> !name.equalsIgnoreCase(NONE_KEYWORD))
                    .filter(name -> findClass(name) == null)
                    .toList();
            if (!unknown.isEmpty()) {
                Alert alert = new Alert(Alert.AlertType.WARNING,
                        "These names don't match any class in QuPath's class list and will be skipped:\n"
                                + String.join(", ", unknown));
                alert.initOwner(qupath.getStage());
                alert.setHeaderText(null);
                alert.showAndWait();
            }
        });
    }

    private static List<String> parseNames(String text) {
        List<String> names = new ArrayList<>();
        if (text != null) {
            for (String part : text.split(",")) {
                String name = part.trim();
                if (!name.isEmpty())
                    names.add(name);
            }
        }
        System.out.println(TAG + "class names in user list: " + names);
        return names;
    }

    /** Look a name up in QuPath's class list; null if there is no exact match. */
    private PathClass findClass(String name) {
        PathClass match = qupath.getAvailablePathClasses().stream()
                .filter(pc -> pc != null && pc != PathClass.NULL_CLASS && pc.toString().equals(name))
                .findFirst()
                .orElse(null);
        System.out.println(TAG + "class name '" + name + "': " + (match == null ? "no match" : "found"));
        return match;
    }

    /** Classes to step through, in order. A null entry means unclassified. */
    private List<PathClass> buildCycle() {
        List<String> names = parseNames(classList.get());
        List<PathClass> cycle = new ArrayList<>();

        if (names.isEmpty()) {
            // No user list: unclassified -> every QuPath class
            cycle.add(null);
            for (PathClass pathClass : qupath.getAvailablePathClasses()) {
                if (pathClass != null && pathClass != PathClass.NULL_CLASS)
                    cycle.add(pathClass);
            }
        } else {
            for (String name : names) {
                boolean isNone = name.equalsIgnoreCase(NONE_KEYWORD);
                PathClass pathClass = isNone ? null : findClass(name);
                boolean valid = isNone || pathClass != null;
                if (valid && !cycle.contains(pathClass))
                    cycle.add(pathClass);
            }
        }
        System.out.println(TAG + "cycle order (null = unclassified): " + cycle);
        return cycle;
    }

    // ---------------------------------------------------------------
    // Toolbar tool
    // ---------------------------------------------------------------

    /**
     * QuPath calls registerTool when the tool is selected
     * and deregisterTool when another tool takes over.
     */
    private class CycleClassTool implements PathTool {

        private final ReadOnlyStringWrapper name = new ReadOnlyStringWrapper("Cycle cell class");
        private final ReadOnlyObjectWrapper<Node> icon = new ReadOnlyObjectWrapper<>(createIcon());
        private final Map<QuPathViewer, EventHandler<MouseEvent>> handlers = new HashMap<>();

        @Override
        public void registerTool(QuPathViewer viewer) {
            System.out.println(TAG + "tool activated for a viewer");
            EventHandler<MouseEvent> handler = e -> {
                EventType<? extends MouseEvent> type = e.getEventType();
                if (type == MouseEvent.MOUSE_PRESSED)
                    handlePress(viewer, e);
                else if (type == MouseEvent.MOUSE_DRAGGED)
                    handleDrag(viewer, e);
                else if (type == MouseEvent.MOUSE_RELEASED)
                    stopPanning();
            };
            EventHandler<MouseEvent> previous = handlers.put(viewer, handler);
            if (previous != null)
                viewer.getView().removeEventHandler(MouseEvent.ANY, previous);
            viewer.getView().addEventHandler(MouseEvent.ANY, handler);
        }

        @Override
        public void deregisterTool(QuPathViewer viewer) {
            System.out.println(TAG + "tool deactivated for a viewer");
            stopPanning();
            EventHandler<MouseEvent> handler = handlers.remove(viewer);
            if (handler != null)
                viewer.getView().removeEventHandler(MouseEvent.ANY, handler);
        }

        @Override
        public ReadOnlyStringProperty nameProperty() {
            System.out.println(TAG + "nameProperty() called");
            return name.getReadOnlyProperty();
        }

        @Override
        public ReadOnlyObjectProperty<Node> iconProperty() {
            System.out.println(TAG + "iconProperty() called");
            return icon.getReadOnlyProperty();
        }
    }

    // private static Node createIcon() {
    // double size = QuPathGUI.TOOLBAR_ICON_SIZE;
    // double radius = size * 0.22;
    // Pane pane = new Pane(
    // new Circle(size * 0.50, size * 0.28, radius, Color.rgb(200, 0, 0)),
    // new Circle(size * 0.27, size * 0.70, radius, Color.rgb(0, 160, 0)),
    // new Circle(size * 0.73, size * 0.70, radius, Color.rgb(0, 0, 200)));
    // pane.setMinSize(size, size);
    // pane.setPrefSize(size, size);
    // pane.setMaxSize(size, size);
    // System.out.println(TAG + "toolbar icon created");
    // return pane;
    // }

    private static Node createIcon() {
        int size = QuPathGUI.TOOLBAR_ICON_SIZE;
        double radius = size * 0.22;
        double[][] centres = { { 0.50, 0.28 }, { 0.27, 0.70 }, { 0.73, 0.70 } };
        Color[] colours = { Color.rgb(200, 0, 0), Color.rgb(0, 160, 0), Color.rgb(0, 0, 200) };

        // Draw three anti-aliased dots straight into an image
        WritableImage image = new WritableImage(size, size);
        PixelWriter writer = image.getPixelWriter();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                for (int i = 0; i < centres.length; i++) {
                    double dx = x + 0.5 - centres[i][0] * size;
                    double dy = y + 0.5 - centres[i][1] * size;
                    double coverage = Math.max(0, Math.min(1, radius + 0.5 - Math.sqrt(dx * dx + dy * dy)));
                    if (coverage > 0) {
                        Color c = colours[i];
                        writer.setColor(x, y, new Color(c.getRed(), c.getGreen(), c.getBlue(), coverage));
                    }
                }
            }
        }

        System.out.println(TAG + "toolbar icon created");
        return new ImageView(image);
    }

    private void stopPanning() {
        panAnchor = null;
        panViewer = null;
    }

    private void handleDrag(QuPathViewer viewer, MouseEvent e) {
        if (panAnchor != null && panViewer == viewer) {
            // Shift the view so the image point pressed on stays under the cursor
            Point2D p = viewer.componentPointToImagePoint(e.getX(), e.getY(), null, false);
            viewer.setCenterPixelLocation(
                    viewer.getCenterPixelX() + panAnchor.getX() - p.getX(),
                    viewer.getCenterPixelY() + panAnchor.getY() - p.getY());
        }
    }

    private void handlePress(QuPathViewer viewer, MouseEvent e) {
        stopPanning();

        if (e.getButton() != MouseButton.PRIMARY) {
            // System.out.println(TAG + "ignored: button was " + e.getButton() + ", not
            // PRIMARY");
            return;
        }

        // if (e.getClickCount() < 2) {
        // System.out.println(TAG + "ignored: click count is " + e.getClickCount() + ",
        // need a double-click");
        // return;
        // }

        PathObjectHierarchy hierarchy = viewer.getHierarchy();
        if (hierarchy == null) {
            // System.out.println(TAG + "ignored: no image (hierarchy) in this viewer");
            return;
        }
        if (!viewer.getOverlayOptions().getShowDetections()) {
            // System.out.println(TAG + "ignored: detections are hidden in the viewer");
            return;
        }

        Point2D p = viewer.componentPointToImagePoint(e.getX(), e.getY(), null, false);
        double x = p.getX();
        double y = p.getY();

        boolean detectionsShown = viewer.getOverlayOptions().getShowDetections();
        PathObject cell = null;
        PathObject ann = null;
        if (detectionsShown) {
            // If cells overlap at this point, take the smallest one
            PathObject obj = PathObjectTools.getObjectsForLocation(
                    hierarchy, x, y, viewer.getZPosition(), viewer.getTPosition(), 0)
                    .stream()
                    // .filter(PathObject::isDetection)
                    .filter(o -> o.hasROI() && o.getROI().contains(x, y))
                    .min(Comparator.comparingDouble(o -> o.getROI().getArea()))
                    .orElse(null);
            if (obj.isDetection()) {
                cell = obj;
            } else if ((obj.isAnnotation()) && (obj.getPathClass() != null)) {
                ann = obj;
            }
        }
        if (cell == null) {
            // Not on a cell:
            if ((e.getClickCount() == 2) && (ann != null)) {
                // double-click on an empty point inside an ROI > toggle the checked status of
                // the ROI
                String ann_class = ann.getPathClass().getName();
                String new_name = null;
                int new_col = 0;
                if (ann_class.startsWith("ROI")) {
                    new_name = ann_class.replace("ROI", "CHK");
                    new_col = ColorTools.packRGB(0, 255, 0);
                } else if (ann_class.startsWith("CHK")) {
                    new_name = ann_class.replace("CHK", "ROI");
                }
                if (new_name != null) {
                    PathClass new_class = PathClass.fromString(new_name);
                    if (new_col != 0) {
                        new_class.setColor(new_col);
                    }
                    ann.setPathClass(new_class);
                    hierarchy.fireObjectClassificationsChangedEvent(this, List.of(ann));
                    return;
                }
            }
            // a drag from here pans the image
            panAnchor = p;
            panViewer = viewer;
            // System.out.println(TAG + "no cell at image position x=" + x + ", y=" + y
            // + ", z=" + viewer.getZPosition() + ", t=" + viewer.getTPosition()
            // + (detectionsShown ? "" : " (detections are hidden)")
            // + ": dragging will pan");
            return;
        }
        PathObject parent = cell.getParent();
        if (parent == null || !parent.isAnnotation() || parent.getPathClass() == null) {
            // System.out.println("selected cell is not inside a labeled annotation and
            // therefore not inside an ROI");
            panAnchor = p;
            panViewer = viewer;
            return;
        }

        String parent_class_name = parent.getPathClass().getName();
        if (!parent_class_name.startsWith("ROI") && !parent_class_name.startsWith("CHK")) {
            // System.out.println("selected cell is not inside an ROI");
            panAnchor = p;
            panViewer = viewer;
            return;
        }

        List<PathClass> cycle = buildCycle();
        if (cycle.isEmpty()) {
            // System.out.println(TAG + "ignored: none of the names in your class list match
            // a QuPath class");
            return;
        }
        String cell_name = cell.getName();
        PathClass cell_path_class = cell.getPathClass();
        String cell_class_name = cell_path_class.getName();
        if (cell_class_name.endsWith(" MM")) {
            cell_class_name = cell_class_name.replace(" MM", "");
            cell_path_class = PathClass.fromString(cell_class_name);
        }

        int max_class_id = cycle.size() - 1;
        if (e.getClickCount() == 1) {
            if (hierarchy.getSelectionModel().isSelected(cell)) {
                if (e.isShortcutDown()) {
                    int next = cycle.indexOf(cell_path_class) - 1;
                    if (next < 0) {
                        next = max_class_id;
                    }
                    cell.setPathClass(cycle.get(next));
                } else {
                    int next = (cycle.indexOf(cell_path_class) + 1) % cycle.size();
                    cell.setPathClass(cycle.get(next));
                }
                if (!cell_name.startsWith("CHK")) {
                    String new_cell_name = String.format("CHK %s", cell_name);
                    cell.setName(new_cell_name);
                }
                hierarchy.fireObjectClassificationsChangedEvent(this, List.of(cell));
                return;
            } else {
                QP.selectObjects(cell);
                // System.out.println(TAG + "ignored: click count is " + e.getClickCount()
                // + " (odd), waiting for the next click to complete a double-click");
                return;
            }
        }
        // hierarchy.getSelectionModel().deselectObject(cell);

        // cell.setPathClass(cycle.get(Math.max(1, max_class_id)));
        if (e.isShortcutDown()) {
            if (max_class_id >= 1) {
                cell.setPathClass(cycle.get(1));
            } else {
                cell.setPathClass(cycle.get(0));
            }
        } else if (e.isShiftDown()) {
            if (max_class_id >= 2) {
                cell.setPathClass(cycle.get(2));
            } else {
                cell.setPathClass(cycle.get(0));
            }
        } else if (e.isAltDown()) {
            if (max_class_id >= 3) {
                cell.setPathClass(cycle.get(3));
            } else {
                cell.setPathClass(cycle.get(0));
            }
        } else {
            cell.setPathClass(cycle.get(0));
        }
        if (!cell_name.startsWith("CHK")) {
            String new_cell_name = String.format("CHK %s", cell_name);
            cell.setName(new_cell_name);
        }
        hierarchy.fireObjectClassificationsChangedEvent(this, List.of(cell));

        if (parent_class_name.startsWith("ROI")) {
            String new_name = parent_class_name.replace("ROI", "CHK");
            PathClass new_class = PathClass.fromString(new_name);
            new_class.setColor(ColorTools.packRGB(0, 255, 0));
            parent.setPathClass(new_class);
            hierarchy.fireObjectClassificationsChangedEvent(this, List.of(parent));
        }
    }
}