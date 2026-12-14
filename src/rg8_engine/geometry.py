"""Indexed point elevations, DZ classifications, and exact TIN section traces."""
from __future__ import annotations

from dataclasses import dataclass
from enum import Enum
import math

import numpy as np

from .tri_reader import TriangleSurface

DEFAULT_TOLERANCE_M = 0.10
# Barycentric tolerance only handles floating error at triangle edges; it is not
# added to the work-grade threshold.
BARYCENTRIC_EPSILON = 1e-12
PROFILE_STATION_EPSILON_M = 1e-9
SURFACE_CONFLICT_EPSILON_M = 1e-7


class EvaluationState(str, Enum):
    AVAILABLE = "AVAILABLE"
    DATA_UNAVAILABLE = "DATA_TIDAK_TERSEDIA"
    SURFACE_CONFLICT = "KONFLIK_PERMUKAAN_PERLU_PEMILIHAN"


class GradeMode(str, Enum):
    CUT = "GALIAN"
    FILL = "TIMBUNAN"


class ComparisonLabel(str, Enum):
    ON_GRADE = "ELEVASI_DALAM_TOLERANSI"
    OVERCUT = "OVERCUT"
    UNDERCUT = "UNDERCUT"
    OVERFILL = "OVERFILL"
    UNDERFILL = "UNDERFILL"
    ABOVE_DESIGN = "DI_ATAS_DESAIN"
    BELOW_DESIGN = "DI_BAWAH_DESAIN"


@dataclass(frozen=True)
class PointSample:
    state: EvaluationState
    elevation_m: float | None = None
    face_ids: tuple[int, ...] = ()
    detail: str = ""


@dataclass(frozen=True)
class Comparison:
    state: EvaluationState
    design_z_m: float | None = None
    topo_z_m: float | None = None
    dz_m: float | None = None
    label: ComparisonLabel | None = None
    mode: GradeMode | None = None
    tolerance_m: float = DEFAULT_TOLERANCE_M
    detail: str = ""


@dataclass(frozen=True)
class ProfilePoint:
    station_m: float
    elevation_m: float


@dataclass(frozen=True)
class Profile:
    """Piecewise linear profile; each item is a disconnected data segment."""

    center_xy_m: tuple[float, float]
    direction_xy: tuple[float, float]
    half_length_m: float
    segments: tuple[tuple[ProfilePoint, ...], ...]


class SectionConflictError(RuntimeError):
    """Overlapping TIN faces yield materially different elevations on a section."""


class GridIndex:
    """Packed 50 m uniform-grid broad phase; only local triangle candidates are queried.

    Cell size is a search-index setting. It does not alter model coordinates,
    geometry, display scale, or section sampling. Very large face bounds use an
    overflow list that is checked with the local cell candidates.
    """

    def __init__(
        self,
        surface: TriangleSurface,
        *,
        cell_size_m: float = 50.0,
        max_cells_per_triangle: int = 64,
    ) -> None:
        if not math.isfinite(cell_size_m) or cell_size_m <= 0.0:
            raise ValueError("cell_size_m must be positive and finite")
        self.surface = surface
        self.cell_size_m = float(cell_size_m)
        self.valid_face_rows = surface.valid_face_rows
        if self.valid_face_rows.size == 0:
            self.grid_origin = (0.0, 0.0)
            self.columns = self.rows = 0
            self.offsets = np.zeros(1, dtype=np.int64)
            self.triangle_ids = np.zeros(0, dtype=np.int32)
            self.overflow_ids = np.zeros(0, dtype=np.int32)
            return

        n = self.valid_face_rows.size
        bounds = np.empty((n, 4), dtype=np.float32)
        chunk_size = 200_000
        for start in range(0, n, chunk_size):
            stop = min(start + chunk_size, n)
            rows = self.valid_face_rows[start:stop]
            ids = surface.face_vertices[rows]
            xy = np.asarray(surface.vertices_local[ids, :2])
            bounds[start:stop, 0] = xy[:, :, 0].min(axis=1)
            bounds[start:stop, 1] = xy[:, :, 1].min(axis=1)
            bounds[start:stop, 2] = xy[:, :, 0].max(axis=1)
            bounds[start:stop, 3] = xy[:, :, 1].max(axis=1)

        xmin, ymin = float(bounds[:, 0].min()), float(bounds[:, 1].min())
        xmax, ymax = float(bounds[:, 2].max()), float(bounds[:, 3].max())
        self.grid_origin = (xmin, ymin)
        self.columns = max(1, int(math.floor((xmax - xmin) / self.cell_size_m)) + 1)
        self.rows = max(1, int(math.floor((ymax - ymin) / self.cell_size_m)) + 1)
        low_x = np.floor((bounds[:, 0].astype(np.float64) - xmin) / self.cell_size_m).astype(np.int32)
        low_y = np.floor((bounds[:, 1].astype(np.float64) - ymin) / self.cell_size_m).astype(np.int32)
        high_x = np.floor((bounds[:, 2].astype(np.float64) - xmin) / self.cell_size_m).astype(np.int32)
        high_y = np.floor((bounds[:, 3].astype(np.float64) - ymin) / self.cell_size_m).astype(np.int32)
        span_x, span_y = high_x - low_x + 1, high_y - low_y + 1
        cell_counts = span_x.astype(np.int64) * span_y.astype(np.int64)
        regular = cell_counts <= int(max_cells_per_triangle)
        self.overflow_ids = self.valid_face_rows[~regular].astype(np.int32, copy=False)

        regular_rows = np.flatnonzero(regular).astype(np.int32, copy=False)
        regular_counts = cell_counts[regular]
        total_entries = int(regular_counts.sum())
        owners = np.repeat(regular_rows, regular_counts)
        starts = np.cumsum(regular_counts, dtype=np.int64) - regular_counts
        repeated_starts = np.repeat(starts, regular_counts)
        within = np.arange(total_entries, dtype=np.int64) - repeated_starts
        cell_x = low_x[owners] + within % span_x[owners]
        cell_y = low_y[owners] + within // span_x[owners]
        keys = cell_y.astype(np.int64) * self.columns + cell_x
        order = np.argsort(keys, kind="stable")
        sorted_keys = keys[order]
        entry_triangle_ids = self.valid_face_rows[owners]
        self.triangle_ids = entry_triangle_ids[order].astype(np.int32, copy=False)
        self.offsets = np.searchsorted(
            sorted_keys, np.arange(self.columns * self.rows + 1, dtype=np.int64), side="left"
        ).astype(np.int64, copy=False)
        del bounds, low_x, low_y, high_x, high_y, span_x, span_y
        del cell_counts, regular, regular_rows, regular_counts, owners, starts
        del repeated_starts, within, cell_x, cell_y, keys, order, sorted_keys, entry_triangle_ids

    def _key(self, x_local: float, y_local: float) -> int | None:
        if self.columns == 0 or self.rows == 0:
            return None
        ix = int(math.floor((x_local - self.grid_origin[0]) / self.cell_size_m))
        iy = int(math.floor((y_local - self.grid_origin[1]) / self.cell_size_m))
        if ix < 0 or iy < 0 or ix >= self.columns or iy >= self.rows:
            return None
        return iy * self.columns + ix

    def candidates_at(self, x_local: float, y_local: float) -> np.ndarray:
        key = self._key(x_local, y_local)
        parts: list[np.ndarray] = []
        if key is not None:
            start, stop = int(self.offsets[key]), int(self.offsets[key + 1])
            if stop > start:
                parts.append(self.triangle_ids[start:stop])
        if self.overflow_ids.size:
            parts.append(self.overflow_ids)
        if not parts:
            return np.zeros(0, dtype=np.int32)
        if len(parts) == 1:
            return parts[0]
        return np.concatenate(parts)

    def candidates_in_bounds(
        self, xmin_local: float, ymin_local: float, xmax_local: float, ymax_local: float
    ) -> np.ndarray:
        if self.columns == 0 or self.rows == 0 or xmax_local < xmin_local or ymax_local < ymin_local:
            return self.overflow_ids.copy()
        x0 = max(0, int(math.floor((xmin_local - self.grid_origin[0]) / self.cell_size_m)))
        y0 = max(0, int(math.floor((ymin_local - self.grid_origin[1]) / self.cell_size_m)))
        x1 = min(self.columns - 1, int(math.floor((xmax_local - self.grid_origin[0]) / self.cell_size_m)))
        y1 = min(self.rows - 1, int(math.floor((ymax_local - self.grid_origin[1]) / self.cell_size_m)))
        if x1 < x0 or y1 < y0:
            return self.overflow_ids.copy()
        cell_ids = [y * self.columns + x for y in range(y0, y1 + 1) for x in range(x0, x1 + 1)]
        parts = [
            self.triangle_ids[int(self.offsets[key]):int(self.offsets[key + 1])]
            for key in cell_ids if self.offsets[key + 1] > self.offsets[key]
        ]
        if self.overflow_ids.size:
            parts.append(self.overflow_ids)
        if not parts:
            return np.zeros(0, dtype=np.int32)
        if len(parts) == 1:
            return parts[0]
        return np.unique(np.concatenate(parts)).astype(np.int32, copy=False)


def _interpolate_candidates(
    surface: TriangleSurface, candidate_rows: np.ndarray, x_local: float, y_local: float
) -> PointSample:
    if candidate_rows.size == 0:
        return PointSample(EvaluationState.DATA_UNAVAILABLE, detail="No valid triangle in indexed cells")
    vertex_ids = surface.face_vertices[candidate_rows]
    points = np.asarray(surface.vertices_local[vertex_ids, :3], dtype=np.float64)
    a, b, c = points[:, 0], points[:, 1], points[:, 2]
    v0, v1 = b[:, :2] - a[:, :2], c[:, :2] - a[:, :2]
    dx, dy = x_local - a[:, 0], y_local - a[:, 1]
    den = v0[:, 0] * v1[:, 1] - v0[:, 1] * v1[:, 0]
    beta = (dx * v1[:, 1] - dy * v1[:, 0]) / den
    gamma = (v0[:, 0] * dy - v0[:, 1] * dx) / den
    alpha = 1.0 - beta - gamma
    inside = (
        (alpha >= -BARYCENTRIC_EPSILON)
        & (beta >= -BARYCENTRIC_EPSILON)
        & (gamma >= -BARYCENTRIC_EPSILON)
    )
    hits = np.flatnonzero(inside)
    if hits.size == 0:
        return PointSample(EvaluationState.DATA_UNAVAILABLE, detail="Point falls outside valid triangles")
    z_local = alpha[hits] * a[hits, 2] + beta[hits] * b[hits, 2] + gamma[hits] * c[hits, 2]
    z_global = z_local + surface.origin[2]
    hit_rows = candidate_rows[hits]
    face_ids = tuple(int(value) for value in surface.face_ids[hit_rows])
    if float(z_global.max() - z_global.min()) > SURFACE_CONFLICT_EPSILON_M:
        return PointSample(
            EvaluationState.SURFACE_CONFLICT, face_ids=face_ids,
            detail="Multiple valid triangles yield materially different elevations at this XY",
        )
    return PointSample(EvaluationState.AVAILABLE, elevation_m=float(z_global[0]), face_ids=face_ids)


def sample_surface(surface: TriangleSurface, index: GridIndex, x_m: float, y_m: float) -> PointSample:
    """Interpolate a unique elevation at world XY or report missing/conflict."""
    x_local, y_local = float(x_m) - surface.origin[0], float(y_m) - surface.origin[1]
    return _interpolate_candidates(surface, index.candidates_at(x_local, y_local), x_local, y_local)


def compare_elevations(
    design: PointSample,
    topo: PointSample,
    *,
    mode: GradeMode | None = None,
    tolerance_m: float = DEFAULT_TOLERANCE_M,
) -> Comparison:
    """Compute DZ = topo - design and classify before display rounding.

    Uses direct binary64 comparison: abs(DZ) <= tolerance_m. No epsilon is
    added to the work threshold.
    """
    if not math.isfinite(tolerance_m) or tolerance_m < 0.0:
        raise ValueError("tolerance_m must be non-negative and finite")
    for item in (design, topo):
        if item.state == EvaluationState.SURFACE_CONFLICT:
            return Comparison(EvaluationState.SURFACE_CONFLICT, mode=mode, tolerance_m=tolerance_m, detail=item.detail)
        if item.state != EvaluationState.AVAILABLE or item.elevation_m is None:
            return Comparison(EvaluationState.DATA_UNAVAILABLE, mode=mode, tolerance_m=tolerance_m, detail=item.detail)
    design_z, topo_z = float(design.elevation_m), float(topo.elevation_m)
    dz = topo_z - design_z
    if abs(dz) <= tolerance_m:
        label = ComparisonLabel.ON_GRADE
    elif mode == GradeMode.CUT:
        label = ComparisonLabel.OVERCUT if dz < -tolerance_m else ComparisonLabel.UNDERCUT
    elif mode == GradeMode.FILL:
        label = ComparisonLabel.UNDERFILL if dz < -tolerance_m else ComparisonLabel.OVERFILL
    else:
        label = ComparisonLabel.BELOW_DESIGN if dz < 0.0 else ComparisonLabel.ABOVE_DESIGN
    return Comparison(
        EvaluationState.AVAILABLE, design_z_m=design_z, topo_z_m=topo_z, dz_m=dz,
        label=label, mode=mode, tolerance_m=tolerance_m,
    )


def _triangle_line_interval(points, center, direction, normal, half_length):
    station = (points[:, :2] - center) @ direction
    side = (points[:, :2] - center) @ normal
    intersections: list[tuple[float, float]] = []
    for i in range(3):
        if side[i] == 0.0:
            intersections.append((float(station[i]), float(points[i, 2])))
    for i, j in ((0, 1), (1, 2), (2, 0)):
        si, sj = float(side[i]), float(side[j])
        if (si < 0.0 < sj) or (sj < 0.0 < si):
            f = si / (si - sj)
            intersections.append((
                float(station[i] + f * (station[j] - station[i])),
                float(points[i, 2] + f * (points[j, 2] - points[i, 2])),
            ))
    if not intersections:
        return None
    intersections.sort(key=lambda item: item[0])
    unique: list[tuple[float, float]] = []
    for item in intersections:
        if not unique or abs(item[0] - unique[-1][0]) > PROFILE_STATION_EPSILON_M:
            unique.append(item)
    lo, zlo = unique[0]
    hi, zhi = unique[-1]
    if lo > half_length or hi < -half_length:
        return None
    clipped_lo, clipped_hi = max(lo, -half_length), min(hi, half_length)
    if hi - lo <= PROFILE_STATION_EPSILON_M:
        t = min(max(lo, -half_length), half_length)
        return t, t, zlo, zhi
    slope = (zhi - zlo) / (hi - lo)
    return (
        clipped_lo, clipped_hi,
        zlo + slope * (clipped_lo - lo),
        zlo + slope * (clipped_hi - lo),
    )


def _profile_z_at(points: list[ProfilePoint], station: float) -> float:
    if len(points) == 1:
        return points[0].elevation_m
    for first, second in zip(points, points[1:]):
        if first.station_m - PROFILE_STATION_EPSILON_M <= station <= second.station_m + PROFILE_STATION_EPSILON_M:
            span = second.station_m - first.station_m
            if abs(span) <= PROFILE_STATION_EPSILON_M:
                return first.elevation_m
            f = (station - first.station_m) / span
            return first.elevation_m + f * (second.elevation_m - first.elevation_m)
    return points[-1].elevation_m


def section_profile(
    surface: TriangleSurface,
    index: GridIndex,
    center_xy_m: tuple[float, float],
    direction_xy: tuple[float, float],
    *,
    half_length_m: float,
) -> Profile:
    """Intersect a finite horizontal section line with a TIN and preserve gaps.

    direction_xy is the section direction. Call both models with the same
    center, direction, and half-length to keep their stations in world space.
    """
    if not math.isfinite(half_length_m) or half_length_m <= 0.0:
        raise ValueError("half_length_m must be positive and finite")
    direction = np.asarray(direction_xy, dtype=np.float64)
    norm = float(np.linalg.norm(direction))
    if not math.isfinite(norm) or norm == 0.0:
        raise ValueError("direction_xy must be a non-zero finite vector")
    direction /= norm
    center_world = np.asarray(center_xy_m, dtype=np.float64)
    center = center_world - np.asarray(surface.origin[:2], dtype=np.float64)
    normal = np.array([-direction[1], direction[0]], dtype=np.float64)
    ends = np.vstack((center - half_length_m * direction, center + half_length_m * direction))
    candidates = index.candidates_in_bounds(
        float(ends[:, 0].min()), float(ends[:, 1].min()),
        float(ends[:, 0].max()), float(ends[:, 1].max()),
    )

    intervals = []
    for row in candidates:
        ids = surface.face_vertices[int(row)]
        points = np.asarray(surface.vertices_local[ids, :3], dtype=np.float64)
        interval = _triangle_line_interval(points, center, direction, normal, half_length_m)
        if interval is not None:
            lo, hi, zlo, zhi = interval
            intervals.append((lo, hi, zlo + surface.origin[2], zhi + surface.origin[2]))
    intervals.sort(key=lambda row: (row[0], row[1]))

    output: list[list[ProfilePoint]] = []
    for lo, hi, zlo, zhi in intervals:
        if not output or lo > output[-1][-1].station_m + PROFILE_STATION_EPSILON_M:
            if hi - lo > PROFILE_STATION_EPSILON_M:
                output.append([ProfilePoint(lo, zlo), ProfilePoint(hi, zhi)])
            else:
                output.append([ProfilePoint(lo, zlo)])
            continue
        current = output[-1]
        current_end, current_start = current[-1].station_m, current[0].station_m
        overlap_lo, overlap_hi = max(lo, current_start), min(hi, current_end)
        if overlap_hi >= overlap_lo - PROFILE_STATION_EPSILON_M:
            for station in (overlap_lo, overlap_hi):
                existing = _profile_z_at(current, station)
                if hi - lo <= PROFILE_STATION_EPSILON_M:
                    incoming = zlo
                else:
                    incoming = zlo + (zhi - zlo) * ((station - lo) / (hi - lo))
                if abs(existing - incoming) > SURFACE_CONFLICT_EPSILON_M:
                    raise SectionConflictError(
                        f"Overlapping section triangles disagree near station {station:g} m"
                    )
        if hi > current_end + PROFILE_STATION_EPSILON_M:
            if abs(lo - current_end) <= PROFILE_STATION_EPSILON_M:
                if abs(zlo - current[-1].elevation_m) > SURFACE_CONFLICT_EPSILON_M:
                    raise SectionConflictError(f"Adjacent profile pieces disagree at station {lo:g} m")
                current.append(ProfilePoint(hi, zhi))
            elif lo < current_end:
                current.append(ProfilePoint(hi, zhi))
            else:
                output.append([ProfilePoint(lo, zlo), ProfilePoint(hi, zhi)])
        elif abs(hi - current_end) <= PROFILE_STATION_EPSILON_M:
            if abs(zhi - current[-1].elevation_m) > SURFACE_CONFLICT_EPSILON_M:
                raise SectionConflictError(f"Adjacent profile pieces disagree at station {hi:g} m")

    return Profile(
        center_xy_m=(float(center_xy_m[0]), float(center_xy_m[1])),
        direction_xy=(float(direction[0]), float(direction[1])),
        half_length_m=float(half_length_m),
        segments=tuple(tuple(seg) for seg in output),
    )
