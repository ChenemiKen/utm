package io.utm.common.geo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Converts between footprints and WKT polygons for PostGIS. WKT is (lon lat),
 * the reverse of {@link Position}'s (lat, lon) order, so the conversion is
 * centralised here and unit-tested.
 */
public final class WktCodec {

    private static final String PREFIX = "POLYGON((";
    private static final String SUFFIX = "))";

    private WktCodec() {}

    /** Encodes the ring as a closed WKT polygon (the first vertex is repeated at the end). */
    public static String toWkt(List<Position> ring) {
        StringBuilder sb = new StringBuilder(PREFIX);
        for (Position p : ring) {
            appendVertex(sb, p).append(',');
        }
        appendVertex(sb, ring.get(0));
        return sb.append(SUFFIX).toString();
    }

    /** Parses a WKT polygon (outer ring only) and drops the closing vertex. */
    public static List<Position> fromWkt(String wkt) {
        String s = wkt.trim();
        if (!s.regionMatches(true, 0, PREFIX, 0, PREFIX.length()) || !s.endsWith(SUFFIX)) {
            throw new IllegalArgumentException("not a simple POLYGON((...)): " + wkt);
        }
        String body = s.substring(PREFIX.length(), s.length() - SUFFIX.length());
        if (body.contains("(")) {
            throw new IllegalArgumentException("polygons with holes are not supported: " + wkt);
        }
        List<Position> ring = new ArrayList<>();
        for (String pair : body.split(",")) {
            String[] xy = pair.trim().split("\\s+");
            if (xy.length != 2) {
                throw new IllegalArgumentException("bad coordinate pair '" + pair + "' in " + wkt);
            }
            ring.add(new Position(Double.parseDouble(xy[1]), Double.parseDouble(xy[0])));
        }
        if (ring.size() > 1 && ring.get(0).equals(ring.get(ring.size() - 1))) {
            ring.remove(ring.size() - 1);
        }
        return List.copyOf(ring);
    }

    private static StringBuilder appendVertex(StringBuilder sb, Position p) {
        return sb.append(String.format(Locale.ROOT, "%.8f %.8f", p.lon(), p.lat()));
    }
}
