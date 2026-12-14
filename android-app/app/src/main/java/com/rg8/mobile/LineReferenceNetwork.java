package com.rg8.mobile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Provisional EDG word-8 design lines, split into disconnected and branched chains. */
public final class LineReferenceNetwork {
    private static final double DISTANCE_TIE_EPSILON = 1e-6;
    private static final double STRAIGHT_TANGENT_EPSILON = 1e-10;

    public enum State { RESOLVED, AMBIGUOUS, MISSING }

    public static final class Choice {
        public final int edgeId;
        public final int marker;
        public final String chainId;
        public final double distanceMeters;
        public final double projectedX, projectedY;
        public final double tangentX, tangentY;

        private Choice(int edgeId, int marker, String chainId, double distanceMeters,
                       double projectedX, double projectedY, double tangentX, double tangentY) {
            this.edgeId = edgeId; this.marker = marker; this.chainId = chainId;
            this.distanceMeters = distanceMeters; this.projectedX = projectedX; this.projectedY = projectedY;
            this.tangentX = tangentX; this.tangentY = tangentY;
        }

        public double sectionX() { return -tangentY; }
        public double sectionY() { return tangentX; }
    }

    public static final class Nearest {
        public final State state;
        public final List<Choice> choices;
        public final String detail;

        private Nearest(State state, List<Choice> choices, String detail) {
            this.state = state; this.choices = choices; this.detail = detail;
        }

        public Choice selected() { return state == State.RESOLVED && !choices.isEmpty() ? choices.get(0) : null; }
    }

    public static final class Chain {
        public final String id;
        public final int marker;
        public final int[] vertexIds;
        public final int[] edgeIds;
        public final boolean closed;

        private Chain(String id, int marker, int[] vertexIds, int[] edgeIds, boolean closed) {
            this.id = id; this.marker = marker; this.vertexIds = vertexIds;
            this.edgeIds = edgeIds; this.closed = closed;
        }
    }

    public static final class Station {
        public final String id;
        public final String chainId;
        public final double chainStationMeters;
        public final double x, y;
        public final double tangentX, tangentY;
        public final boolean needsSelection;

        private Station(String id, String chainId, double chainStationMeters,
                        double x, double y, double tangentX, double tangentY, boolean needsSelection) {
            this.id = id; this.chainId = chainId; this.chainStationMeters = chainStationMeters;
            this.x = x; this.y = y; this.tangentX = tangentX; this.tangentY = tangentY;
            this.needsSelection = needsSelection;
        }

        public boolean hasTangent() { return !Double.isNaN(tangentX) && !Double.isNaN(tangentY); }
        public double sectionX() { return hasTangent() ? -tangentY : Double.NaN; }
        public double sectionY() { return hasTangent() ? tangentX : Double.NaN; }
    }

    private static final class EdgeRecord {
        final int id, marker, a, b;
        final double ax, ay, bx, by;
        String chainId;
        EdgeRecord(int id, int marker, int a, int b, double ax, double ay, double bx, double by) {
            this.id = id; this.marker = marker; this.a = a; this.b = b;
            this.ax = ax; this.ay = ay; this.bx = bx; this.by = by;
        }
    }

    private static final class Walk {
        final List<Integer> vertices = new ArrayList<>();
        final List<Integer> edges = new ArrayList<>();
        boolean closed;
    }

    private final List<EdgeRecord> segments;
    private final List<Chain> chains;
    private final Map<Integer, EdgeRecord> byEdge;
    private final Map<String, Chain> byChain;
    private final Map<Long, Integer> degrees;

    private LineReferenceNetwork(List<EdgeRecord> segments, List<Chain> chains, Map<Long, Integer> degrees) {
        this.segments = segments;
        this.chains = chains;
        this.degrees = degrees;
        this.byEdge = new HashMap<>();
        for (EdgeRecord edge : segments) byEdge.put(edge.id, edge);
        this.byChain = new HashMap<>();
        for (Chain chain : chains) byChain.put(chain.id, chain);
    }

    public static LineReferenceNetwork build(TriangleSurface surface) {
        TreeMap<Integer, List<EdgeRecord>> byMarker = new TreeMap<>();
        for (int i = 0; i < surface.candidateEdgeIds.length; i++) {
            int id = surface.candidateEdgeIds[i];
            int a = surface.candidateEdgeVertices[i * 2];
            int b = surface.candidateEdgeVertices[i * 2 + 1];
            if (a == b) continue;
            double ax = surface.originX + surface.localX(a), ay = surface.originY + surface.localY(a);
            double bx = surface.originX + surface.localX(b), by = surface.originY + surface.localY(b);
            if (ax == bx && ay == by) continue;
            int marker = surface.candidateEdgeMarkers[i];
            byMarker.computeIfAbsent(marker, unused -> new ArrayList<>())
                    .add(new EdgeRecord(id, marker, a, b, ax, ay, bx, by));
        }

        ArrayList<EdgeRecord> segments = new ArrayList<>();
        ArrayList<Chain> chains = new ArrayList<>();
        HashMap<Long, Integer> degreeByMarkerVertex = new HashMap<>();
        for (Map.Entry<Integer, List<EdgeRecord>> markerEntry : byMarker.entrySet()) {
            int marker = markerEntry.getKey();
            List<EdgeRecord> records = markerEntry.getValue();
            records.sort(Comparator.comparingInt(edge -> edge.id));
            HashMap<Integer, ArrayList<Integer>> adjacency = new HashMap<>();
            HashMap<Integer, EdgeRecord> recordById = new HashMap<>();
            for (EdgeRecord edge : records) {
                recordById.put(edge.id, edge);
                adjacency.computeIfAbsent(edge.a, unused -> new ArrayList<>()).add(edge.id);
                adjacency.computeIfAbsent(edge.b, unused -> new ArrayList<>()).add(edge.id);
            }
            for (Map.Entry<Integer, ArrayList<Integer>> vertex : adjacency.entrySet()) {
                Collections.sort(vertex.getValue());
                degreeByMarkerVertex.put(degreeKey(marker, vertex.getKey()), vertex.getValue().size());
            }
            ArrayList<Integer> vertices = new ArrayList<>(adjacency.keySet());
            Collections.sort(vertices);
            Set<Integer> visited = new HashSet<>();
            ArrayList<Walk> walks = new ArrayList<>();
            for (int vertex : vertices) {
                List<Integer> incident = adjacency.get(vertex);
                if (incident.size() == 2) continue;
                for (int edge : incident) if (!visited.contains(edge)) {
                    walks.add(walk(vertex, edge, adjacency, recordById, visited));
                }
            }
            while (visited.size() < records.size()) {
                int startVertex = Integer.MAX_VALUE;
                for (EdgeRecord edge : records) if (!visited.contains(edge.id)) {
                    startVertex = Math.min(startVertex, Math.min(edge.a, edge.b));
                }
                int firstEdge = Integer.MAX_VALUE;
                for (int edge : adjacency.get(startVertex)) if (!visited.contains(edge)) firstEdge = Math.min(firstEdge, edge);
                if (firstEdge == Integer.MAX_VALUE) break;
                walks.add(walk(startVertex, firstEdge, adjacency, recordById, visited));
            }

            int chainNumber = 1;
            for (Walk walk : walks) {
                String chainId = String.format(Locale.ROOT, "m%d-c%03d", marker, chainNumber++);
                int[] vertexIds = toIntArray(walk.vertices);
                int[] edgeIds = toIntArray(walk.edges);
                Chain chain = new Chain(chainId, marker, vertexIds, edgeIds, walk.closed);
                chains.add(chain);
                for (int edgeId : edgeIds) {
                    EdgeRecord edge = recordById.get(edgeId);
                    edge.chainId = chainId;
                    segments.add(edge);
                }
            }
        }
        segments.sort(Comparator.comparingInt(edge -> edge.id));
        return new LineReferenceNetwork(segments, chains, degreeByMarkerVertex);
    }

    private static Walk walk(int startVertex, int firstEdge, Map<Integer, ArrayList<Integer>> adjacency,
                             Map<Integer, EdgeRecord> records, Set<Integer> visited) {
        Walk path = new Walk();
        path.vertices.add(startVertex);
        int currentVertex = startVertex;
        int edgeId = firstEdge;
        while (!visited.contains(edgeId)) {
            visited.add(edgeId);
            path.edges.add(edgeId);
            EdgeRecord edge = records.get(edgeId);
            int nextVertex = currentVertex == edge.a ? edge.b : edge.a;
            path.vertices.add(nextVertex);
            List<Integer> nextEdges = adjacency.get(nextVertex);
            if (nextEdges.size() != 2) break;
            int nextEdge = Integer.MAX_VALUE;
            for (int candidate : nextEdges) {
                if (candidate != edgeId && !visited.contains(candidate)) { nextEdge = candidate; break; }
            }
            if (nextEdge == Integer.MAX_VALUE) break;
            currentVertex = nextVertex;
            edgeId = nextEdge;
        }
        path.closed = path.vertices.size() > 2
                && path.vertices.get(0).equals(path.vertices.get(path.vertices.size() - 1));
        return path;
    }

    public Nearest closest(double x, double y) { return closest(x, y, null, null); }

    public Nearest closest(double x, double y, Integer selectedEdgeId, String lockedChainId) {
        if (segments.isEmpty()) return new Nearest(State.MISSING, Collections.emptyList(), "Garis acuan native tidak ditemukan");
        List<EdgeRecord> pool = segments;
        if (selectedEdgeId != null) {
            EdgeRecord chosen = byEdge.get(selectedEdgeId);
            if (chosen == null) return new Nearest(State.MISSING, Collections.emptyList(), "Edge pilihan tidak tersedia");
            pool = Collections.singletonList(chosen);
        } else if (lockedChainId != null) {
            Chain chain = byChain.get(lockedChainId);
            if (chain == null) return new Nearest(State.MISSING, Collections.emptyList(), "Rangkaian pilihan tidak tersedia");
            Set<Integer> wanted = new HashSet<>();
            for (int edge : chain.edgeIds) wanted.add(edge);
            ArrayList<EdgeRecord> selected = new ArrayList<>();
            for (EdgeRecord edge : segments) if (wanted.contains(edge.id)) selected.add(edge);
            pool = selected;
        }
        ArrayList<Choice> choices = new ArrayList<>();
        for (EdgeRecord edge : pool) {
            double dx = edge.bx - edge.ax, dy = edge.by - edge.ay;
            double length2 = dx * dx + dy * dy;
            if (length2 <= 0.0) continue;
            double fraction = ((x - edge.ax) * dx + (y - edge.ay) * dy) / length2;
            fraction = Math.max(0.0, Math.min(1.0, fraction));
            double px = edge.ax + fraction * dx, py = edge.ay + fraction * dy;
            double distance = Math.hypot(x - px, y - py);
            double[] tangent = canonical(dx, dy);
            choices.add(new Choice(edge.id, edge.marker, edge.chainId, distance, px, py, tangent[0], tangent[1]));
        }
        if (choices.isEmpty()) return new Nearest(State.MISSING, choices, "Tidak ada garis native nondegenerat");
        choices.sort(Comparator.comparingDouble((Choice choice) -> choice.distanceMeters).thenComparingInt(choice -> choice.edgeId));
        if (selectedEdgeId != null) return new Nearest(State.RESOLVED, Collections.singletonList(choices.get(0)), "");
        double minimum = choices.get(0).distanceMeters;
        ArrayList<Choice> tied = new ArrayList<>();
        for (Choice choice : choices) if (choice.distanceMeters <= minimum + DISTANCE_TIE_EPSILON) tied.add(choice);
        if (tied.size() == 1 || parallelUndirected(tied)) {
            return new Nearest(State.RESOLVED, Collections.singletonList(tied.get(0)),
                    tied.size() == 1 ? "" : "Arah sejajar; edge ID terkecil dipilih stabil");
        }
        return new Nearest(State.AMBIGUOUS, tied, "Beberapa garis sama dekat dengan arah berbeda; pilih acuan");
    }

    public List<Station> stations(double intervalMeters) {
        if (!Double.isFinite(intervalMeters) || intervalMeters <= 0.0) throw new IllegalArgumentException("Interval harus positif dan finite");
        ArrayList<Station> result = new ArrayList<>();
        for (Chain chain : chains) {
            int count = chain.vertexIds.length;
            if (count < 2) continue;
            double[] cumulative = new double[count];
            for (int i = 1; i < count; i++) {
                double[] a = vertexPoint(chain.vertexIds[i - 1], chain.marker);
                double[] b = vertexPoint(chain.vertexIds[i], chain.marker);
                cumulative[i] = cumulative[i - 1] + Math.hypot(b[0] - a[0], b[1] - a[1]);
            }
            double total = cumulative[count - 1];
            if (total <= 0.0) continue;
            long stationCount = (long) Math.floor((total + 1e-10) / intervalMeters);
            for (long n = 0; n <= stationCount; n++) {
                double station = n * intervalMeters;
                result.add(pointTangent(chain, cumulative, station));
            }
        }
        return result;
    }

    private Station pointTangent(Chain chain, double[] cumulative, double station) {
        int count = chain.vertexIds.length;
        int vertexIndex = 0;
        while (vertexIndex < cumulative.length && cumulative[vertexIndex] < station) vertexIndex++;
        if (vertexIndex < cumulative.length && Math.abs(cumulative[vertexIndex] - station) <= 1e-9) {
            int index = Math.min(vertexIndex, count - 1);
            int vertexId = chain.vertexIds[index];
            int degree = degrees.getOrDefault(degreeKey(chain.marker, vertexId), 0);
            if (chain.closed && index == count - 1) index = 0;
            if (chain.closed && index == 0) {
                return vertexTangent(chain, index, vertexId, degree, count - 2, 1, station);
            }
            if (index > 0 && index < count - 1) {
                return vertexTangent(chain, index, vertexId, degree, index - 1, index + 1, station);
            }
            double[] here = vertexPoint(vertexId, chain.marker);
            if (degree > 2) return new Station(stationId(chain, station), chain.id, station, here[0], here[1], Double.NaN, Double.NaN, true);
            int other = index == 0 ? 1 : count - 2;
            double[] neighbor = vertexPoint(chain.vertexIds[other], chain.marker);
            double[] tangent = index == 0 ? canonical(neighbor[0] - here[0], neighbor[1] - here[1])
                    : canonical(here[0] - neighbor[0], here[1] - neighbor[1]);
            return new Station(stationId(chain, station), chain.id, station, here[0], here[1], tangent[0], tangent[1], false);
        }
        int edgeIndex = Math.max(0, Math.min(count - 2, vertexIndex - 1));
        double[] a = vertexPoint(chain.vertexIds[edgeIndex], chain.marker);
        double[] b = vertexPoint(chain.vertexIds[edgeIndex + 1], chain.marker);
        double length = cumulative[edgeIndex + 1] - cumulative[edgeIndex];
        if (length <= 0.0) return new Station(stationId(chain, station), chain.id, station, a[0], a[1], Double.NaN, Double.NaN, true);
        double fraction = (station - cumulative[edgeIndex]) / length;
        double[] tangent = canonical(b[0] - a[0], b[1] - a[1]);
        return new Station(stationId(chain, station), chain.id, station,
                a[0] + fraction * (b[0] - a[0]), a[1] + fraction * (b[1] - a[1]),
                tangent[0], tangent[1], false);
    }

    private Station vertexTangent(Chain chain, int index, int vertexId, int degree,
                                  int beforeIndex, int afterIndex, double station) {
        double[] before = vertexPoint(chain.vertexIds[beforeIndex], chain.marker);
        double[] here = vertexPoint(vertexId, chain.marker);
        double[] after = vertexPoint(chain.vertexIds[afterIndex], chain.marker);
        double[] incoming = unit(here[0] - before[0], here[1] - before[1]);
        double[] outgoing = unit(after[0] - here[0], after[1] - here[1]);
        double cross = incoming[0] * outgoing[1] - incoming[1] * outgoing[0];
        double dot = incoming[0] * outgoing[0] + incoming[1] * outgoing[1];
        if (degree != 2 || Math.abs(cross) > STRAIGHT_TANGENT_EPSILON || dot <= 0.0) {
            return new Station(stationId(chain, station), chain.id, station, here[0], here[1], Double.NaN, Double.NaN, true);
        }
        double[] tangent = canonical(incoming[0] + outgoing[0], incoming[1] + outgoing[1]);
        return new Station(stationId(chain, station), chain.id, station, here[0], here[1], tangent[0], tangent[1], false);
    }

    private double[] vertexPoint(int vertexId, int marker) {
        for (EdgeRecord edge : segments) {
            if (edge.marker == marker && edge.a == vertexId) return new double[] {edge.ax, edge.ay};
            if (edge.marker == marker && edge.b == vertexId) return new double[] {edge.bx, edge.by};
        }
        return new double[] {Double.NaN, Double.NaN};
    }

    private static boolean parallelUndirected(List<Choice> tied) {
        double x = tied.get(0).tangentX, y = tied.get(0).tangentY;
        for (int i = 1; i < tied.size(); i++) {
            double dot = x * tied.get(i).tangentX + y * tied.get(i).tangentY;
            if (Math.abs(dot) < 1.0 - STRAIGHT_TANGENT_EPSILON) return false;
        }
        return true;
    }

    private static double[] canonical(double x, double y) {
        double[] unit = unit(x, y);
        if (unit[0] < 0.0 || (unit[0] == 0.0 && unit[1] < 0.0)) return new double[] {-unit[0], -unit[1]};
        return unit;
    }

    private static double[] unit(double x, double y) {
        double length = Math.hypot(x, y);
        return length == 0.0 ? new double[] {0.0, 0.0} : new double[] {x / length, y / length};
    }

    private static long degreeKey(int marker, int vertex) {
        return (((long) marker) << 32) | (vertex & 0xffffffffL);
    }

    private static String stationId(Chain chain, double station) {
        return String.format(Locale.ROOT, "%s@%gm", chain.id, station);
    }

    private static int[] toIntArray(List<Integer> values) {
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = values.get(i);
        return result;
    }

    public List<Chain> chains() { return Collections.unmodifiableList(chains); }
    public int segmentCount() { return segments.size(); }
}
