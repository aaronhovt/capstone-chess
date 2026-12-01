package engine.gui;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An image read from an SVG file and kept as shapes, so that it is drawn sharply at any
 * size and display scale. Only the part of SVG that the piece artwork uses is read: the
 * {@code svg}, {@code g}, {@code path} and {@code circle} elements; solid colours written as
 * {@code #rgb}, {@code #rrggbb}, {@code black}, {@code white} or {@code none}; the fill, stroke
 * and opacity properties, as attributes or in a {@code style} attribute, with {@code opacity}
 * only at 1 and {@code stroke-dasharray} only at {@code none}; and the {@code matrix},
 * {@code translate}, {@code scale} and {@code rotate} transforms. Anything else makes
 * {@link #read} fail. The {@code svg} element must give its size in {@code width} and
 * {@code height} and must not have a {@code viewBox}. An external DTD named by the file is not
 * loaded.
 *
 * @author Aaron Ho
 */
final class VectorImage {

  /**
   * One shape of the image, filled or stroked with one colour.
   *
   * @param shape The shape, in its element's coordinates.
   * @param transform The transform from the element's coordinates to the image's.
   * @param color The colour.
   * @param stroke The pen the shape's outline is drawn with, or {@code null} to fill the shape.
   */
  private record Layer(Shape shape, AffineTransform transform, Color color, BasicStroke stroke) {
  }

  /** The properties read from attributes and {@code style}, all of them inherited by children. */
  private static final Set<String> PROPERTIES = Set.of("fill", "fill-opacity", "fill-rule",
          "stroke", "stroke-width", "stroke-opacity", "stroke-linecap", "stroke-linejoin",
          "stroke-miterlimit", "stroke-dasharray", "opacity");

  /** One transform of a {@code transform} attribute: its name and its argument list. */
  private static final Pattern TRANSFORM = Pattern.compile("([A-Za-z]+)\\s*\\(([^)]*)\\)");

  /** The text allowed between and around the transforms of a {@code transform} attribute. */
  private static final Pattern TRANSFORM_SEPARATOR = Pattern.compile("[\\s,]*");

  /** The width of the image in its own coordinates. */
  private final double width;

  /** The height of the image in its own coordinates. */
  private final double height;

  /** The shapes of the image, in the order they are painted. */
  private final List<Layer> layers;

  /**
   * Creates an image from its size and shapes.
   *
   * @param width The width in the image's own coordinates.
   * @param height The height in the image's own coordinates.
   * @param layers The shapes, in painting order.
   */
  private VectorImage(final double width, final double height, final List<Layer> layers) {
    this.width = width;
    this.height = height;
    this.layers = List.copyOf(layers);
  }

  /**
   * Reads an image from an SVG document. The stream is read to its end and not closed.
   *
   * @param input The SVG document.
   * @return The image.
   * @throws IOException If the stream cannot be read, the document is not well-formed XML, or it
   *                     uses anything outside the supported part of SVG.
   */
  static VectorImage read(final InputStream input) throws IOException {
    final Element root = parse(input).getDocumentElement();
    if (!root.getTagName().equals("svg")) {
      throw new IOException("The root element is <" + root.getTagName() + ">, not <svg>.");
    }
    if (root.hasAttribute("viewBox")) {
      throw new IOException("The viewBox attribute is not supported.");
    }
    final double width = number(root.getAttribute("width"), "width");
    final double height = number(root.getAttribute("height"), "height");
    final List<Layer> layers = new ArrayList<>();
    readChildren(root, Map.of(), new AffineTransform(), layers);
    return new VectorImage(width, height, layers);
  }

  /**
   * Draws the image scaled to fill the given rectangle. The graphics context is left as it was.
   *
   * @param graphics The graphics context to draw on.
   * @param x The left edge of the rectangle.
   * @param y The top edge of the rectangle.
   * @param drawnWidth The width of the rectangle.
   * @param drawnHeight The height of the rectangle.
   */
  void draw(final Graphics2D graphics, final double x, final double y, final double drawnWidth,
            final double drawnHeight) {
    final Graphics2D canvas = (Graphics2D) graphics.create();
    try {
      canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      canvas.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,
              RenderingHints.VALUE_STROKE_NORMALIZE);
      canvas.translate(x, y);
      canvas.scale(drawnWidth / this.width, drawnHeight / this.height);
      final AffineTransform image = canvas.getTransform();
      for (final Layer layer : this.layers) {
        canvas.setTransform(image);
        canvas.transform(layer.transform());
        canvas.setColor(layer.color());
        if (layer.stroke() == null) {
          canvas.fill(layer.shape());
        } else {
          canvas.setStroke(layer.stroke());
          canvas.draw(layer.shape());
        }
      }
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Parses an XML document without loading any external DTD or entity.
   *
   * @param input The document.
   * @return The parsed document.
   * @throws IOException If the stream cannot be read or the document is not well-formed.
   */
  private static Document parse(final InputStream input) throws IOException {
    try {
      final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
      factory.setExpandEntityReferences(false);
      factory.setXIncludeAware(false);
      return factory.newDocumentBuilder().parse(input);
    } catch (final ParserConfigurationException | SAXException exception) {
      throw new IOException("The SVG document could not be parsed: " + exception.getMessage(),
              exception);
    }
  }

  /**
   * Reads the child elements of an element in document order, adding their shapes to the list.
   * Text and comments are skipped.
   *
   * @param parent The element whose children are read.
   * @param inherited The properties the children inherit.
   * @param transform The transform from the children's coordinates to the image's.
   * @param layers The list the shapes are added to.
   * @throws IOException If a child uses anything outside the supported part of SVG.
   */
  private static void readChildren(final Element parent, final Map<String, String> inherited,
                                   final AffineTransform transform, final List<Layer> layers)
          throws IOException {
    for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child instanceof final Element element) {
        readElement(element, inherited, transform, layers);
      }
    }
  }

  /**
   * Reads one element and, for a group, its children, adding their shapes to the list.
   *
   * @param element The element.
   * @param inherited The properties the element inherits.
   * @param parentTransform The transform from the parent's coordinates to the image's.
   * @param layers The list the shapes are added to.
   * @throws IOException If the element uses anything outside the supported part of SVG.
   */
  private static void readElement(final Element element, final Map<String, String> inherited,
                                   final AffineTransform parentTransform,
                                   final List<Layer> layers) throws IOException {
    final Map<String, String> properties = new HashMap<>(inherited);
    for (final String name : PROPERTIES) {
      if (element.hasAttribute(name)) {
        properties.put(name, element.getAttribute(name).trim());
      }
    }
    readStyle(element.getAttribute("style"), properties);
    if (number(properties.getOrDefault("opacity", "1"), "opacity") != 1) {
      throw new IOException("An opacity other than 1 is not supported.");
    }
    final AffineTransform transform = new AffineTransform(parentTransform);
    transform.concatenate(transform(element.getAttribute("transform")));
    switch (element.getTagName()) {
      case "g" -> readChildren(element, properties, transform, layers);
      case "path" -> addLayers(path(element.getAttribute("d"), windingRule(properties)),
              properties, transform, layers);
      case "circle" -> {
        final double cx = number(element.getAttribute("cx"), "cx", 0);
        final double cy = number(element.getAttribute("cy"), "cy", 0);
        final double r = number(element.getAttribute("r"), "r");
        addLayers(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r), properties, transform,
                layers);
      }
      default -> throw new IOException("The element <" + element.getTagName() +
              "> is not supported.");
    }
  }

  /**
   * Reads the declarations of a {@code style} attribute into the property map, replacing the
   * values already there.
   *
   * @param style The attribute's text, empty when the element has none.
   * @param properties The property map.
   * @throws IOException If a declaration is malformed or names an unsupported property.
   */
  private static void readStyle(final String style, final Map<String, String> properties)
          throws IOException {
    for (final String declaration : style.split(";")) {
      if (declaration.isBlank()) {
        continue;
      }
      final int colon = declaration.indexOf(':');
      if (colon < 0) {
        throw new IOException("The style declaration \"" + declaration + "\" has no colon.");
      }
      final String name = declaration.substring(0, colon).trim();
      if (!PROPERTIES.contains(name)) {
        throw new IOException("The style property " + name + " is not supported.");
      }
      properties.put(name, declaration.substring(colon + 1).trim());
    }
  }

  /**
   * Adds the fill and then the stroke of a shape, each as a layer. A fill or stroke whose colour
   * is {@code none} or fully transparent adds nothing, and so does a stroke of zero width.
   *
   * @param shape The shape, in its element's coordinates.
   * @param properties The element's properties.
   * @param transform The transform from the element's coordinates to the image's.
   * @param layers The list the layers are added to.
   * @throws IOException If a property has an unsupported value.
   */
  private static void addLayers(final Shape shape, final Map<String, String> properties,
                                final AffineTransform transform, final List<Layer> layers)
          throws IOException {
    final Color fill = paint(properties, "fill", "black", "fill-opacity");
    if (fill != null) {
      layers.add(new Layer(shape, transform, fill, null));
    }
    final Color stroke = paint(properties, "stroke", "none", "stroke-opacity");
    final double strokeWidth = number(properties.getOrDefault("stroke-width", "1"),
            "stroke-width");
    if (stroke != null && strokeWidth > 0) {
      layers.add(new Layer(shape, transform, stroke, stroke(properties, strokeWidth)));
    }
  }

  /**
   * Returns the colour of a fill or stroke.
   *
   * @param properties The element's properties.
   * @param name The colour property, {@code fill} or {@code stroke}.
   * @param absent The colour used when the property is not given.
   * @param opacityName The property holding the colour's opacity, from 0 to 1.
   * @return The colour with the opacity as its alpha, or {@code null} for none.
   * @throws IOException If the colour or the opacity cannot be read.
   */
  private static Color paint(final Map<String, String> properties, final String name,
                             final String absent, final String opacityName) throws IOException {
    final String value = properties.getOrDefault(name, absent);
    if (value.equals("none")) {
      return null;
    }
    final double opacity = Math.clamp(number(properties.getOrDefault(opacityName, "1"),
            opacityName), 0.0, 1.0);
    if (opacity == 0) {
      return null;
    }
    final Color color = color(value);
    return new Color(color.getRed(), color.getGreen(), color.getBlue(),
            (int) Math.round(opacity * 255));
  }

  /**
   * Reads a colour.
   *
   * @param value The colour as {@code #rgb}, {@code #rrggbb}, {@code black} or {@code white}.
   * @return The colour, opaque.
   * @throws IOException If the colour is written any other way.
   */
  private static Color color(final String value) throws IOException {
    switch (value) {
      case "black" -> {
        return Color.BLACK;
      }
      case "white" -> {
        return Color.WHITE;
      }
      default -> {
        if (value.matches("#[0-9A-Fa-f]{6}")) {
          return new Color(Integer.parseInt(value.substring(1), 16));
        }
        if (value.matches("#[0-9A-Fa-f]{3}")) {
          final int r = Character.digit(value.charAt(1), 16);
          final int g = Character.digit(value.charAt(2), 16);
          final int b = Character.digit(value.charAt(3), 16);
          return new Color(r * 17, g * 17, b * 17);
        }
        throw new IOException("The colour " + value + " is not supported.");
      }
    }
  }

  /**
   * Returns the pen for a stroke.
   *
   * @param properties The element's properties.
   * @param strokeWidth The stroke's width, greater than zero.
   * @return The pen.
   * @throws IOException If a stroke property has an unsupported value.
   */
  private static BasicStroke stroke(final Map<String, String> properties,
                                    final double strokeWidth) throws IOException {
    final int cap = switch (properties.getOrDefault("stroke-linecap", "butt")) {
      case "butt" -> BasicStroke.CAP_BUTT;
      case "round" -> BasicStroke.CAP_ROUND;
      case "square" -> BasicStroke.CAP_SQUARE;
      default -> throw new IOException("The stroke-linecap " +
              properties.get("stroke-linecap") + " is not supported.");
    };
    final int join = switch (properties.getOrDefault("stroke-linejoin", "miter")) {
      case "miter" -> BasicStroke.JOIN_MITER;
      case "round" -> BasicStroke.JOIN_ROUND;
      case "bevel" -> BasicStroke.JOIN_BEVEL;
      default -> throw new IOException("The stroke-linejoin " +
              properties.get("stroke-linejoin") + " is not supported.");
    };
    if (!properties.getOrDefault("stroke-dasharray", "none").equals("none")) {
      throw new IOException("A stroke-dasharray other than none is not supported.");
    }
    final double miterLimit = number(properties.getOrDefault("stroke-miterlimit", "4"),
            "stroke-miterlimit");
    return new BasicStroke((float) strokeWidth, cap, join, (float) Math.max(1, miterLimit));
  }

  /**
   * Returns the winding rule a path is filled with.
   *
   * @param properties The path's properties.
   * @return {@link Path2D#WIND_NON_ZERO} or {@link Path2D#WIND_EVEN_ODD}.
   * @throws IOException If the {@code fill-rule} is neither {@code nonzero} nor
   *                     {@code evenodd}.
   */
  private static int windingRule(final Map<String, String> properties) throws IOException {
    return switch (properties.getOrDefault("fill-rule", "nonzero")) {
      case "nonzero" -> Path2D.WIND_NON_ZERO;
      case "evenodd" -> Path2D.WIND_EVEN_ODD;
      default -> throw new IOException("The fill-rule " + properties.get("fill-rule") +
              " is not supported.");
    };
  }

  /**
   * Reads a {@code transform} attribute.
   *
   * @param text The attribute's text, empty when the element has none.
   * @return The transform, the identity for an empty attribute.
   * @throws IOException If the attribute is malformed or uses an unsupported transform.
   */
  private static AffineTransform transform(final String text) throws IOException {
    final AffineTransform result = new AffineTransform();
    final Matcher matcher = TRANSFORM.matcher(text);
    int end = 0;
    while (matcher.find()) {
      if (!TRANSFORM_SEPARATOR.matcher(text.substring(end, matcher.start())).matches()) {
        throw new IOException("The transform \"" + text + "\" is malformed.");
      }
      final double[] arguments = numbers(matcher.group(2), "transform");
      final int count = arguments.length;
      switch (matcher.group(1)) {
        case "matrix" -> {
          requireArguments(text, count == 6);
          result.concatenate(new AffineTransform(arguments));
        }
        case "translate" -> {
          requireArguments(text, count == 1 || count == 2);
          result.translate(arguments[0], count == 2 ? arguments[1] : 0);
        }
        case "scale" -> {
          requireArguments(text, count == 1 || count == 2);
          result.scale(arguments[0], count == 2 ? arguments[1] : arguments[0]);
        }
        case "rotate" -> {
          requireArguments(text, count == 1 || count == 3);
          final double angle = Math.toRadians(arguments[0]);
          if (count == 3) {
            result.rotate(angle, arguments[1], arguments[2]);
          } else {
            result.rotate(angle);
          }
        }
        default -> throw new IOException("The transform " + matcher.group(1) +
                " is not supported.");
      }
      end = matcher.end();
    }
    if (!TRANSFORM_SEPARATOR.matcher(text.substring(end)).matches()) {
      throw new IOException("The transform \"" + text + "\" is malformed.");
    }
    return result;
  }

  /**
   * Fails when a transform has the wrong number of arguments.
   *
   * @param text The whole {@code transform} attribute, for the message.
   * @param valid Whether the number of arguments is right.
   * @throws IOException If it is not.
   */
  private static void requireArguments(final String text, final boolean valid)
          throws IOException {
    if (!valid) {
      throw new IOException("The transform \"" + text + "\" has the wrong number of arguments.");
    }
  }

  /**
   * Reads a list of numbers separated by white space or commas.
   *
   * @param text The list, which may be empty.
   * @param name What the list belongs to, for the message.
   * @return The numbers.
   * @throws IOException If an item is not a number.
   */
  private static double[] numbers(final String text, final String name) throws IOException {
    final String trimmed = text.trim();
    if (trimmed.isEmpty()) {
      return new double[0];
    }
    final String[] items = trimmed.split("[\\s,]+");
    final double[] values = new double[items.length];
    for (int i = 0; i < items.length; i++) {
      values[i] = number(items[i], name);
    }
    return values;
  }

  /**
   * Reads a number, using a default when the text is empty.
   *
   * @param text The number, or the empty string for none.
   * @param name What the number is, for the message.
   * @param absent The value returned for the empty string.
   * @return The number.
   * @throws IOException If the text is neither empty nor a number.
   */
  private static double number(final String text, final String name, final double absent)
          throws IOException {
    return text.isBlank() ? absent : number(text, name);
  }

  /**
   * Reads a number.
   *
   * @param text The number.
   * @param name What the number is, for the message.
   * @return The number.
   * @throws IOException If the text is not a finite number.
   */
  private static double number(final String text, final String name) throws IOException {
    try {
      final double value = Double.parseDouble(text.trim());
      if (Double.isFinite(value)) {
        return value;
      }
    } catch (final NumberFormatException ignored) {
    }
    throw new IOException("The " + name + " \"" + text + "\" is not a number.");
  }

  /**
   * Reads the path data of a {@code path} element into a shape. Every path command is supported,
   * in absolute and relative form.
   *
   * @param data The path data.
   * @param windingRule The winding rule the path is filled with.
   * @return The path.
   * @throws IOException If the path data is malformed.
   */
  private static Path2D path(final String data, final int windingRule) throws IOException {
    final PathData reader = new PathData(data);
    final Path2D.Double path = new Path2D.Double(windingRule);
    double x = 0;
    double y = 0;
    double startX = 0;
    double startY = 0;
    double controlX = 0;
    double controlY = 0;
    char command = 0;
    char previous = 0;
    while (!reader.atEnd()) {
      if (reader.atCommand()) {
        command = reader.command();
      } else if (command == 0 || command == 'Z' || command == 'z') {
        throw reader.error("a command");
      }
      if (previous == 0 && command != 'M' && command != 'm') {
        throw reader.error("a moveto command");
      }
      final char upper = Character.toUpperCase(command);
      final boolean relative = Character.isLowerCase(command);
      final double originX = relative ? x : 0;
      final double originY = relative ? y : 0;
      switch (upper) {
        case 'M' -> {
          x = originX + reader.number();
          y = originY + reader.number();
          path.moveTo(x, y);
          startX = x;
          startY = y;
          command = relative ? 'l' : 'L';
        }
        case 'L' -> {
          x = originX + reader.number();
          y = originY + reader.number();
          path.lineTo(x, y);
        }
        case 'H' -> {
          x = originX + reader.number();
          path.lineTo(x, y);
        }
        case 'V' -> {
          y = originY + reader.number();
          path.lineTo(x, y);
        }
        case 'C', 'S' -> {
          final double x1;
          final double y1;
          if (upper == 'C') {
            x1 = originX + reader.number();
            y1 = originY + reader.number();
          } else if (previous == 'C' || previous == 'S') {
            x1 = 2 * x - controlX;
            y1 = 2 * y - controlY;
          } else {
            x1 = x;
            y1 = y;
          }
          controlX = originX + reader.number();
          controlY = originY + reader.number();
          x = originX + reader.number();
          y = originY + reader.number();
          path.curveTo(x1, y1, controlX, controlY, x, y);
        }
        case 'Q', 'T' -> {
          if (upper == 'Q') {
            controlX = originX + reader.number();
            controlY = originY + reader.number();
          } else if (previous == 'Q' || previous == 'T') {
            controlX = 2 * x - controlX;
            controlY = 2 * y - controlY;
          } else {
            controlX = x;
            controlY = y;
          }
          x = originX + reader.number();
          y = originY + reader.number();
          path.quadTo(controlX, controlY, x, y);
        }
        case 'A' -> {
          final double rx = reader.number();
          final double ry = reader.number();
          final double rotation = reader.number();
          final boolean largeArc = reader.flag();
          final boolean sweep = reader.flag();
          final double endX = originX + reader.number();
          final double endY = originY + reader.number();
          arcTo(path, x, y, rx, ry, rotation, largeArc, sweep, endX, endY);
          x = endX;
          y = endY;
        }
        case 'Z' -> {
          path.closePath();
          x = startX;
          y = startY;
        }
        default -> throw reader.error("a command, not " + command);
      }
      previous = upper;
    }
    return path;
  }

  /**
   * Appends an elliptical arc to a path, following the SVG rules for arc parameters: radii that
   * are too small are scaled up, a zero radius draws a straight line, and an arc that ends where
   * it starts draws nothing.
   *
   * @param path The path, whose current point is the start of the arc.
   * @param x0 The x coordinate of the start.
   * @param y0 The y coordinate of the start.
   * @param radiusX The x radius.
   * @param radiusY The y radius.
   * @param rotation The rotation of the ellipse's x axis, in degrees.
   * @param largeArc Whether the arc spans more than 180 degrees.
   * @param sweep Whether the arc is drawn in the direction of increasing angle.
   * @param x The x coordinate of the end.
   * @param y The y coordinate of the end.
   */
  private static void arcTo(final Path2D path, final double x0, final double y0,
                            final double radiusX, final double radiusY, final double rotation,
                            final boolean largeArc, final boolean sweep, final double x,
                            final double y) {
    if (x0 == x && y0 == y) {
      return;
    }
    double rx = Math.abs(radiusX);
    double ry = Math.abs(radiusY);
    if (rx == 0 || ry == 0) {
      path.lineTo(x, y);
      return;
    }
    final double phi = Math.toRadians(rotation % 360);
    final double cos = Math.cos(phi);
    final double sin = Math.sin(phi);
    final double halfX = (x0 - x) / 2;
    final double halfY = (y0 - y) / 2;
    final double x1 = cos * halfX + sin * halfY;
    final double y1 = -sin * halfX + cos * halfY;
    final double lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry);
    if (lambda > 1) {
      rx *= Math.sqrt(lambda);
      ry *= Math.sqrt(lambda);
    }
    final double rx2 = rx * rx;
    final double ry2 = ry * ry;
    final double denominator = rx2 * y1 * y1 + ry2 * x1 * x1;
    double factor = Math.sqrt(Math.max(0, (rx2 * ry2 - denominator) / denominator));
    if (largeArc == sweep) {
      factor = -factor;
    }
    final double centreX1 = factor * rx * y1 / ry;
    final double centreY1 = -factor * ry * x1 / rx;
    final double centreX = cos * centreX1 - sin * centreY1 + (x0 + x) / 2;
    final double centreY = sin * centreX1 + cos * centreY1 + (y0 + y) / 2;
    final double startX = (x1 - centreX1) / rx;
    final double startY = (y1 - centreY1) / ry;
    final double endX = (-x1 - centreX1) / rx;
    final double endY = (-y1 - centreY1) / ry;
    final double start = Math.atan2(startY, startX);
    double extent = Math.atan2(startX * endY - startY * endX, startX * endX + startY * endY);
    if (!sweep && extent > 0) {
      extent -= 2 * Math.PI;
    } else if (sweep && extent < 0) {
      extent += 2 * Math.PI;
    }
    final Arc2D arc = new Arc2D.Double(-rx, -ry, 2 * rx, 2 * ry, -Math.toDegrees(start),
            -Math.toDegrees(extent), Arc2D.OPEN);
    final AffineTransform placement = AffineTransform.getTranslateInstance(centreX, centreY);
    placement.rotate(phi);
    path.append(placement.createTransformedShape(arc), true);
  }

  /** Reads the commands, numbers and flags of path data from left to right. */
  private static final class PathData {

    /** The path data. */
    private final String text;

    /** The index of the next character to read. */
    private int position;

    /**
     * Starts reading path data at its first command.
     *
     * @param text The path data.
     */
    PathData(final String text) {
      this.text = text;
      skipSeparators();
    }

    /**
     * Returns whether everything has been read.
     *
     * @return Whether only white space and commas were left.
     */
    boolean atEnd() {
      return this.position >= this.text.length();
    }

    /**
     * Returns whether the next item is a command letter.
     *
     * @return Whether the next character is a letter.
     */
    boolean atCommand() {
      return !atEnd() && Character.isLetter(this.text.charAt(this.position));
    }

    /**
     * Reads a command letter.
     *
     * @return The letter.
     */
    char command() {
      final char letter = this.text.charAt(this.position++);
      skipSeparators();
      return letter;
    }

    /**
     * Reads a number, which may run straight into the next one, as in {@code 1.5.5} or
     * {@code 1-2}.
     *
     * @return The number.
     * @throws IOException If the next item is not a number.
     */
    double number() throws IOException {
      final int start = this.position;
      if (start < this.text.length() && (peek() == '+' || peek() == '-')) {
        this.position++;
      }
      boolean digits = skipDigits();
      if (!atEnd() && peek() == '.') {
        this.position++;
        digits |= skipDigits();
      }
      if (!digits) {
        this.position = start;
        throw error("a number");
      }
      if (!atEnd() && (peek() == 'e' || peek() == 'E')) {
        final int exponent = this.position;
        this.position++;
        if (!atEnd() && (peek() == '+' || peek() == '-')) {
          this.position++;
        }
        if (!skipDigits()) {
          this.position = exponent;
        }
      }
      final double value = Double.parseDouble(this.text.substring(start, this.position));
      skipSeparators();
      return value;
    }

    /**
     * Reads an arc flag, a single {@code 0} or {@code 1} that may run straight into the next
     * item.
     *
     * @return Whether the flag is {@code 1}.
     * @throws IOException If the next item is not a flag.
     */
    boolean flag() throws IOException {
      if (atEnd() || (peek() != '0' && peek() != '1')) {
        throw error("a flag");
      }
      final boolean set = this.text.charAt(this.position++) == '1';
      skipSeparators();
      return set;
    }

    /**
     * Returns an exception saying what was expected at the current position.
     *
     * @param expected What was expected.
     * @return The exception.
     */
    IOException error(final String expected) {
      return new IOException("Expected " + expected + " at position " + this.position +
              " of the path data \"" + this.text + "\".");
    }

    /**
     * Returns the next character without reading it.
     *
     * @return The character.
     */
    private char peek() {
      return this.text.charAt(this.position);
    }

    /**
     * Reads past any digits.
     *
     * @return Whether there was at least one.
     */
    private boolean skipDigits() {
      final int start = this.position;
      while (!atEnd() && peek() >= '0' && peek() <= '9') {
        this.position++;
      }
      return this.position > start;
    }

    /** Reads past white space and commas. */
    private void skipSeparators() {
      while (!atEnd() && (Character.isWhitespace(peek()) || peek() == ',')) {
        this.position++;
      }
    }
  }
}
