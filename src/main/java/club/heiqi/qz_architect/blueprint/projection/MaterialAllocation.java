package club.heiqi.qz_architect.blueprint.projection;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 同一精确库存只分配一次；可增广重排匹配，避免宽需求抢占窄需求造成虚假缺料。 */
public final class MaterialAllocation {
    private final Map<MaterialRequirement, Map<MaterialIdentity, Long>> assigned;
    private final Map<MaterialRequirement, Long> missing;
    private MaterialAllocation(Map<MaterialRequirement, Map<MaterialIdentity, Long>> assigned,
        Map<MaterialRequirement, Long> missing) { this.assigned = assigned; this.missing = missing; }
    public Map<MaterialRequirement, Long> missing() { return Collections.unmodifiableMap(missing); }
    public Map<MaterialIdentity, Long> forRequirement(MaterialRequirement requirement) {
        Map<MaterialIdentity, Long> value = assigned.get(requirement);
        return value == null ? Collections.<MaterialIdentity, Long>emptyMap() : Collections.unmodifiableMap(value);
    }
    public static MaterialAllocation plan(Map<MaterialRequirement, Long> requests, Map<MaterialIdentity, Long> stock) {
        List<MaterialRequirement> requirements = new ArrayList<MaterialRequirement>(requests.keySet());
        Collections.sort(requirements);
        List<MaterialIdentity> identities = new ArrayList<MaterialIdentity>(stock.keySet());
        Collections.sort(identities);
        int sink = Math.addExact(Math.addExact(requirements.size(), identities.size()), 1);
        List<List<Edge>> graph = new ArrayList<List<Edge>>(sink + 1);
        for (int i = 0; i <= sink; i++) graph.add(new ArrayList<Edge>());
        Edge[] requested = new Edge[requirements.size()];
        for (int r = 0; r < requirements.size(); r++) {
            long amount = requests.get(requirements.get(r));
            if (amount <= 0) throw new IllegalArgumentException("Material requirement must be positive");
            requested[r] = add(graph,0,r + 1,amount);
            for (int i = 0; i < identities.size(); i++) {
                if (requirements.get(r).matches(identities.get(i))) add(graph,r + 1,requirements.size() + i + 1,amount);
            }
        }
        for (int i = 0; i < identities.size(); i++) {
            long amount = stock.get(identities.get(i));
            if (amount < 0) throw new IllegalArgumentException("Material stock must be non-negative");
            add(graph,requirements.size() + i + 1,sink,amount);
        }
        for (;;) {
            Edge[] previous = new Edge[sink + 1];
            boolean[] visited = new boolean[sink + 1]; visited[0] = true;
            ArrayDeque<Integer> queue = new ArrayDeque<Integer>(); queue.add(0);
            while (!queue.isEmpty() && !visited[sink]) {
                int node = queue.remove();
                for (Edge edge : graph.get(node)) {
                    if (edge.left > 0 && !visited[edge.to]) {
                        visited[edge.to] = true; previous[edge.to] = edge; queue.add(edge.to);
                    }
                }
            }
            if (!visited[sink]) break;
            long moved = Long.MAX_VALUE;
            for (int n = sink; n != 0; n = previous[n].from) moved = Math.min(moved,previous[n].left);
            for (int n = sink; n != 0; n = previous[n].from) {
                Edge edge = previous[n]; edge.left -= moved; edge.reverse.left = Math.addExact(edge.reverse.left,moved);
            }
        }
        Map<MaterialRequirement, Map<MaterialIdentity, Long>> assigned = new LinkedHashMap<MaterialRequirement, Map<MaterialIdentity, Long>>();
        Map<MaterialRequirement, Long> missing = new LinkedHashMap<MaterialRequirement, Long>();
        for (int r = 0; r < requirements.size(); r++) {
            MaterialRequirement requirement = requirements.get(r);
            if (requested[r].left > 0) missing.put(requirement,requested[r].left);
            Map<MaterialIdentity, Long> amounts = new LinkedHashMap<MaterialIdentity, Long>();
            for (Edge edge : graph.get(r + 1)) {
                if (edge.to > requirements.size() && edge.to < sink && edge.reverse.left > 0)
                    amounts.put(identities.get(edge.to - requirements.size() - 1),edge.reverse.left);
            }
            assigned.put(requirement,amounts);
        }
        return new MaterialAllocation(assigned,missing);
    }
    private static Edge add(List<List<Edge>> graph,int from,int to,long amount) {
        Edge edge = new Edge(from,to,amount), reverse = new Edge(to,from,0);
        edge.reverse = reverse; reverse.reverse = edge; graph.get(from).add(edge); graph.get(to).add(reverse); return edge;
    }
    private static final class Edge {
        final int from, to; long left; Edge reverse;
        Edge(int from,int to,long left) { this.from = from; this.to = to; this.left = left; }
    }
}
