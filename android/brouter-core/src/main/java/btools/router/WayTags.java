package btools.router;

/** Read-only access to the patched engine's package-private edge metadata. */
public final class WayTags {
  private WayTags() {}
  public static String at(OsmPathElement node) {
    return node.message == null ? null : node.message.wayKeyValues;
  }
}
