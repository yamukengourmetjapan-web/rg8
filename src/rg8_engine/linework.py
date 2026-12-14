"""Provisional native design-line references from non-zero EDG word 8 markers."""
from __future__ import annotations

from dataclasses import dataclass
import math

import numpy as np

from .tri_reader import TriangleSurface

DISTANCE_TIE_EPSILON_M = 1e-6
STRAIGHT_TANGENT_EPSILON = 1e-10


@dataclass(frozen=True)
class ReferenceChoice:
    edge_id: int
    marker: int
    chain_id: str
    distance_m: float
    projected_xy_m: tuple[float, float]
    tangent_xy: tuple[float, float]


@dataclass(frozen=True)
class NearestReference:
    state: str
    choices: tuple[ReferenceChoice, ...]
    detail: str = ""

    @property
    def selected(self) -> ReferenceChoice | None:
        return self.choices[0] if self.state == "RESOLVED" and self.choices else None

    @property
    def section_direction_xy(self) -> tuple[float, float] | None:
        selected = self.selected
        if selected is None:
            return None
        tx, ty = selected.tangent_xy
        return -ty, tx


@dataclass(frozen=True)
class LineChain:
    chain_id: str
    marker: int
    vertex_ids: tuple[int, ...]
    edge_ids: tuple[int, ...]
    closed: bool


@dataclass(frozen=True)
class SectionStation:
    station_id: str
    chain_id: str
    chain_station_m: float
    center_xy_m: tuple[float, float]
    tangent_xy: tuple[float, float] | None
    section_direction_xy: tuple[float, float] | None
    needs_selection: bool


class LineReferenceNetwork:
    """Connected components and simple paths; branch/corner choices stay visible."""

    def __init__(self, segments, vertex_xy, degrees, chains):
        self.segments = tuple(segments)
        self.vertex_xy = vertex_xy
        self.degrees = degrees
        self.chains = tuple(chains)
        self._by_edge = {segment.edge_id: segment for segment in self.segments}
        self._chain_by_id = {chain.chain_id: chain for chain in self.chains}
        self._edge_to_chain = {
            edge_id: chain.chain_id for chain in self.chains for edge_id in chain.edge_ids
        }

    def closest(
        self,
        x_m: float,
        y_m: float,
        *,
        selected_edge_id: int | None = None,
        locked_chain_id: str | None = None,
    ) -> NearestReference:
        if not self.segments:
            return NearestReference("MISSING", (), "No native linework candidates were found")
        if selected_edge_id is not None:
            if selected_edge_id not in self._by_edge:
                return NearestReference("MISSING", (), f"Selected edge {selected_edge_id} is unavailable")
            pool = [self._by_edge[selected_edge_id]]
        elif locked_chain_id is not None:
            if locked_chain_id not in self._chain_by_id:
                return NearestReference("MISSING", (), f"Locked chain {locked_chain_id} is unavailable")
            wanted = set(self._chain_by_id[locked_chain_id].edge_ids)
            pool = [s for s in self.segments if s.edge_id in wanted]
        else:
            pool = list(self.segments)

        choices = []
        point = np.array([float(x_m), float(y_m)], dtype=np.float64)
        for segment in pool:
            a, b = np.asarray(segment.a_xy_m), np.asarray(segment.b_xy_m)
            delta = b - a
            length2 = float(delta @ delta)
            if length2 <= 0.0:
                continue
            fraction = min(1.0, max(0.0, float((point - a) @ delta) / length2))
            projected = a + fraction * delta
            distance = float(np.linalg.norm(point - projected))
            tangent = _canonical_unit(delta)
            choices.append(ReferenceChoice(
                segment.edge_id, segment.marker, segment.chain_id, distance,
                (float(projected[0]), float(projected[1])),
                (float(tangent[0]), float(tangent[1])),
            ))
        if not choices:
            return NearestReference("MISSING", (), "No non-degenerate candidate line remains")
        choices.sort(key=lambda c: (c.distance_m, c.edge_id))
        nearest_distance = choices[0].distance_m
        tied = tuple(c for c in choices if c.distance_m <= nearest_distance + DISTANCE_TIE_EPSILON_M)
        if selected_edge_id is not None:
            return NearestReference("RESOLVED", (tied[0],))
        if len(tied) == 1:
            return NearestReference("RESOLVED", tied)
        if _parallel_as_undirected_lines(tied):
            return NearestReference("RESOLVED", (tied[0],), "Coincident smooth tangents; stable edge ID selected")
        return NearestReference(
            "AMBIGUOUS", tied,
            "Several equally near line candidates have different local directions; choose or lock a reference",
        )

    def section_stations(self, interval_m: float = 30.0) -> tuple[SectionStation, ...]:
        if not math.isfinite(interval_m) or interval_m <= 0.0:
            raise ValueError("interval_m must be positive and finite")
        result: list[SectionStation] = []
        for chain in self.chains:
            points = [self.vertex_xy[vid] for vid in chain.vertex_ids]
            lengths = [float(np.linalg.norm(np.asarray(b) - np.asarray(a))) for a, b in zip(points, points[1:])]
            cumulative = np.concatenate(([0.0], np.cumsum(lengths)))
            total = float(cumulative[-1]) if cumulative.size else 0.0
            if total <= 0.0:
                continue
            count = int(math.floor((total + 1e-10) / interval_m))
            for n in range(count + 1):
                station = float(n * interval_m)
                center, tangent, needs_selection = self._point_tangent(chain, points, lengths, cumulative, station)
                section_dir = None if tangent is None else (-tangent[1], tangent[0])
                result.append(SectionStation(
                    f"{chain.chain_id}@{station:g}m", chain.chain_id, station, center,
                    tangent, section_dir, needs_selection,
                ))
        return tuple(result)

    def _point_tangent(self, chain, points, lengths, cumulative, station):
        vertex_index = int(np.searchsorted(cumulative, station, side="left"))
        if vertex_index < len(cumulative) and abs(float(cumulative[vertex_index]) - station) <= 1e-9:
            vertex_index = min(vertex_index, len(points) - 1)
            vertex_id = chain.vertex_ids[vertex_index]
            degree = self.degrees.get((chain.marker, vertex_id), 0)
            if chain.closed and vertex_index == len(points) - 1:
                vertex_index = 0
            if chain.closed and vertex_index == 0:
                prev_point, this_point, next_point = points[-2], points[0], points[1]
                return self._vertex_tangent(chain, vertex_id, degree, prev_point, this_point, next_point)
            if 0 < vertex_index < len(points) - 1:
                return self._vertex_tangent(
                    chain, vertex_id, degree, points[vertex_index-1], points[vertex_index], points[vertex_index+1]
                )
            if degree > 2:
                p = points[vertex_index]
                return p, None, True
            if vertex_index == 0:
                delta = np.asarray(points[1]) - np.asarray(points[0])
            else:
                delta = np.asarray(points[-1]) - np.asarray(points[-2])
            unit = _canonical_unit(delta)
            return points[vertex_index], (float(unit[0]), float(unit[1])), False

        edge_index = max(0, min(len(lengths)-1, int(np.searchsorted(cumulative, station, side="right") - 1)))
        if lengths[edge_index] <= 0.0:
            return points[edge_index], None, True
        fraction = (station - float(cumulative[edge_index])) / lengths[edge_index]
        point = np.asarray(points[edge_index]) + fraction * (np.asarray(points[edge_index+1])-np.asarray(points[edge_index]))
        unit = _canonical_unit(np.asarray(points[edge_index+1])-np.asarray(points[edge_index]))
        return (float(point[0]), float(point[1])), (float(unit[0]), float(unit[1])), False

    def _vertex_tangent(self, chain, vertex_id, degree, before, here, after):
        if degree != 2:
            return here, None, True
        incoming = _unit(np.asarray(here) - np.asarray(before))
        outgoing = _unit(np.asarray(after) - np.asarray(here))
        cross = float(incoming[0] * outgoing[1] - incoming[1] * outgoing[0])
        dot = float(incoming @ outgoing)
        if abs(cross) > STRAIGHT_TANGENT_EPSILON or dot <= 0.0:
            return here, None, True
        tangent = _canonical_unit(incoming + outgoing)
        return here, (float(tangent[0]), float(tangent[1])), False


def _unit(vector):
    length = float(np.linalg.norm(vector))
    if length == 0.0:
        return np.zeros(2, dtype=np.float64)
    return vector / length


def _canonical_unit(vector):
    unit = _unit(np.asarray(vector, dtype=np.float64))
    if unit[0] < 0.0 or (unit[0] == 0.0 and unit[1] < 0.0):
        unit = -unit
    return unit


def _parallel_as_undirected_lines(choices):
    base = np.asarray(choices[0].tangent_xy)
    return all(abs(float(base @ np.asarray(choice.tangent_xy))) >= 1.0 - STRAIGHT_TANGENT_EPSILON for choice in choices[1:])


def build_reference_network(surface: TriangleSurface) -> LineReferenceNetwork:
    """Build separate marker groups and chains from provisional native candidates."""
    segments = []
    vertex_xy: dict[int, tuple[float, float]] = {}
    degrees: dict[tuple[int, int], int] = {}
    chains: list[LineChain] = []
    marker_to_records: dict[int, list[tuple[int, int, int]]] = {}
    for edge_id, pair, marker in zip(
        surface.candidate_edge_ids,
        surface.candidate_edge_vertex_ids,
        surface.candidate_edge_markers,
    ):
        a, b = int(pair[0]), int(pair[1])
        marker_value = int(marker)
        if a == b:
            continue
        ax, ay, _ = surface.global_vertex(a)
        bx, by, _ = surface.global_vertex(b)
        if ax == bx and ay == by:
            continue
        vertex_xy[a], vertex_xy[b] = (ax, ay), (bx, by)
        marker_to_records.setdefault(marker_value, []).append((int(edge_id), a, b))

    # Build chains independently for each marker value; disconnected and
    # branched components are split into paths at vertices whose degree != 2.
    segment_chain: dict[int, str] = {}
    for marker in sorted(marker_to_records):
        records = marker_to_records[marker]
        adjacency: dict[int, list[int]] = {}
        record_by_id = {edge_id: (a, b) for edge_id, a, b in records}
        for edge_id, a, b in records:
            adjacency.setdefault(a, []).append(edge_id)
            adjacency.setdefault(b, []).append(edge_id)
        for vertex_id, incident in adjacency.items():
            degrees[(marker, vertex_id)] = len(incident)
            incident.sort()

        visited: set[int] = set()
        marker_chains: list[tuple[list[int], list[int], bool]] = []

        def walk(start_vertex: int, first_edge: int):
            path_vertices = [start_vertex]
            path_edges = []
            current_vertex, edge_id = start_vertex, first_edge
            while edge_id not in visited:
                visited.add(edge_id)
                path_edges.append(edge_id)
                a, b = record_by_id[edge_id]
                next_vertex = b if current_vertex == a else a
                path_vertices.append(next_vertex)
                if len(adjacency[next_vertex]) != 2:
                    break
                choices = [candidate for candidate in adjacency[next_vertex] if candidate != edge_id and candidate not in visited]
                if not choices:
                    break
                current_vertex, edge_id = next_vertex, choices[0]
            closed = len(path_vertices) > 2 and path_vertices[0] == path_vertices[-1]
            marker_chains.append((path_vertices, path_edges, closed))

        for vertex_id in sorted(adjacency):
            if len(adjacency[vertex_id]) == 2:
                continue
            for edge_id in adjacency[vertex_id]:
                if edge_id not in visited:
                    walk(vertex_id, edge_id)
        while len(visited) < len(record_by_id):
            remaining = set(record_by_id) - visited
            start_vertex = min(v for edge_id in remaining for v in record_by_id[edge_id])
            first_edge = min(edge_id for edge_id in adjacency[start_vertex] if edge_id in remaining)
            walk(start_vertex, first_edge)

        for index, (path_vertices, path_edges, closed) in enumerate(marker_chains, start=1):
            chain_id = f"m{marker}-c{index:03d}"
            chain = LineChain(chain_id, marker, tuple(path_vertices), tuple(path_edges), closed)
            chains.append(chain)
            for edge_id in path_edges:
                segment_chain[edge_id] = chain_id

    for marker, records in marker_to_records.items():
        for edge_id, a, b in records:
            p0, p1 = vertex_xy[a], vertex_xy[b]
            segments.append(_Segment(
                edge_id=edge_id, marker=marker, vertex_a=a, vertex_b=b,
                a_xy_m=p0, b_xy_m=p1, chain_id=segment_chain[edge_id],
            ))
    segments.sort(key=lambda segment: segment.edge_id)
    return LineReferenceNetwork(segments, vertex_xy, degrees, chains)


@dataclass(frozen=True)
class _Segment:
    edge_id: int
    marker: int
    vertex_a: int
    vertex_b: int
    a_xy_m: tuple[float, float]
    b_xy_m: tuple[float, float]
    chain_id: str
