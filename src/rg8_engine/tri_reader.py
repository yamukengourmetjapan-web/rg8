"""Reader for the observed MineScape TRIAFILE package variant.

The byte layout is inferred from two audited files, not a vendor byte-level
specification. Unknown signatures/layouts are rejected; connectivity is
reconstructed from recorded edges and is never retriangulated.
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from typing import Callable

import numpy as np

MAGIC = b"TRIAFILE"
TRI_HEADER_BYTES = 104
FACE_RECORD_BYTES = 4
EDGE_RECORD_WORDS = 9
EDGE_RECORD_BYTES = EDGE_RECORD_WORDS * 4
VERTEX_RECORD_WORDS = 4
VERTEX_RECORD_BYTES = VERTEX_RECORD_WORDS * 4
FACE_MASK = 0x00FFFFFF
NO_FACE = FACE_MASK
DELETED_VERTEX_FLAG = 1 << 24


class PackageError(ValueError):
    """Selected package is incomplete, invalid, or an unsupported variant."""


class ImportCancelled(RuntimeError):
    """Caller requested cancellation between validation stages."""


@dataclass(frozen=True)
class TriangleSurface:
    """Reconstructed active faces plus source identity and diagnostics.

    vertices_local maps the original float32 records. face_vertices preserves
    connectivity in vertex-record index space.
    """

    tri_path: Path
    origin: tuple[float, float, float]
    unit_label: str
    unit_code: str
    header_words: tuple[int, ...]
    vertices_local: np.memmap
    face_vertices: np.ndarray
    face_ids: np.ndarray
    face_area_xy: np.ndarray
    valid_face_rows: np.ndarray
    zero_area_face_ids: np.ndarray
    edge_count: int
    active_edge_count: int
    boundary_edge_count: int
    interior_edge_count: int
    allocated_vertex_count: int
    active_vertex_count: int
    used_vertex_count: int
    candidate_edge_ids: np.ndarray
    candidate_edge_vertex_ids: np.ndarray
    candidate_edge_markers: np.ndarray

    @property
    def active_face_count(self) -> int:
        return int(self.face_ids.size)

    @property
    def valid_face_count(self) -> int:
        return int(self.valid_face_rows.size)

    @property
    def candidate_edge_count(self) -> int:
        return int(self.candidate_edge_ids.size)

    @property
    def package_name(self) -> str:
        return self.tri_path.stem

    def global_vertex(self, vertex_id: int) -> tuple[float, float, float]:
        local = self.vertices_local[vertex_id, :3].astype(np.float64)
        return tuple(float(local[i] + self.origin[i]) for i in range(3))


def _check_cancel(cancel: Callable[[], bool] | None) -> None:
    if cancel is not None and cancel():
        raise ImportCancelled("Import cancelled by caller")


def _notify(callback: Callable[[str, float], None] | None, stage: str, progress: float) -> None:
    if callback is not None:
        callback(stage, progress)


def _read_header(path: Path):
    try:
        with path.open("rb") as stream:
            header = stream.read(TRI_HEADER_BYTES)
    except OSError as exc:
        raise PackageError(f"Cannot read {path}: {exc}") from exc
    if len(header) != TRI_HEADER_BYTES:
        raise PackageError(f"TRI header is shorter than {TRI_HEADER_BYTES} bytes")
    if header[:8] != MAGIC:
        raise PackageError(f"Unsupported TRI signature {header[:8]!r}; expected {MAGIC!r}")

    origin = tuple(float(value) for value in np.frombuffer(header[8:32], dtype="<f8"))
    if len(origin) != 3 or not np.isfinite(origin).all():
        raise PackageError("TRI origin is missing or contains a non-finite value")
    try:
        unit_label = header[32:48].decode("ascii", errors="strict").strip(" \0")
    except UnicodeDecodeError as exc:
        raise PackageError("TRI unit field is not valid ASCII") from exc
    unit_aliases = {"metre": "m", "metres": "m", "meter": "m", "meters": "m"}
    unit_code = unit_aliases.get(unit_label.casefold())
    if unit_code is None:
        raise PackageError(f"Unsupported or missing TRI unit {unit_label!r}; this engine requires metres")

    words = tuple(int(value) for value in np.frombuffer(header[64:104], dtype="<u4"))
    if len(words) != 10 or words[0] != 0 or words[8] != 1 or words[9] != 0xFFFFFFFF:
        raise PackageError("TRI header markers do not match the observed supported variant")
    face_count, edge_count, vertex_count = words[1:4]
    if min(face_count, edge_count, vertex_count) <= 0:
        raise PackageError("TRI declares an empty face, edge, or vertex table")
    if face_count >= NO_FACE:
        raise PackageError("TRI face count exceeds the observed 24-bit edge-reference range")
    if words[4] > face_count or words[6] > vertex_count:
        raise PackageError("TRI deleted count exceeds its allocated record count")
    return origin, unit_label, unit_code, words, face_count, edge_count, vertex_count


def load_triangle_package(
    tri_path: str | Path,
    *,
    on_progress: Callable[[str, float], None] | None = None,
    cancel: Callable[[], bool] | None = None,
) -> TriangleSurface:
    """Validate and load a TRI plus matching .tri.edg and .tri.vrt components."""

    path = Path(tri_path)
    if path.suffix.casefold() != ".tri":
        raise PackageError("Select a .tri file; its matching .tri.edg and .tri.vrt are required")
    edge_path = Path(str(path) + ".edg")
    vertex_path = Path(str(path) + ".vrt")
    for required in (path, edge_path, vertex_path):
        if not required.is_file():
            raise PackageError(f"Incomplete package: missing {required.name}")

    _check_cancel(cancel)
    origin, unit_label, unit_code, words, face_count, edge_count, vertex_count = _read_header(path)
    expected_tri_bytes = TRI_HEADER_BYTES + face_count * FACE_RECORD_BYTES
    if path.stat().st_size != expected_tri_bytes:
        raise PackageError(
            f"TRI size mismatch: expected {expected_tri_bytes} bytes, found {path.stat().st_size}"
        )
    for component, count, record_bytes, label in (
        (edge_path, edge_count, EDGE_RECORD_BYTES, "EDG"),
        (vertex_path, vertex_count, VERTEX_RECORD_BYTES, "VRT"),
    ):
        expected = count * record_bytes
        if component.stat().st_size != expected:
            raise PackageError(
                f"{label} size mismatch: expected {expected} bytes, found {component.stat().st_size}"
            )
    _notify(on_progress, "header_and_sizes_validated", 0.08)

    face_words = np.memmap(path, dtype="<u4", mode="r", offset=TRI_HEADER_BYTES, shape=(face_count,))
    edges = np.memmap(edge_path, dtype="<u4", mode="r", shape=(edge_count, EDGE_RECORD_WORDS))
    vertices = np.memmap(vertex_path, dtype="<f4", mode="r", shape=(vertex_count, VERTEX_RECORD_WORDS))
    _check_cancel(cancel)

    active_face_mask = (face_words & 1) == 0
    active_face_ids = np.flatnonzero(active_face_mask).astype(np.int32, copy=False)
    if face_count - active_face_ids.size != words[4]:
        raise PackageError("Active/deleted face counts disagree with the TRI header")
    if not np.isfinite(np.asarray(vertices[:, :3])).all():
        raise PackageError("VRT contains a non-finite XYZ coordinate")
    vertex_flags = vertices[:, 3].view("<u4")
    deleted_vertex_mask = (vertex_flags & DELETED_VERTEX_FLAG) != 0
    deleted_vertex_count = int(np.count_nonzero(deleted_vertex_mask))
    if deleted_vertex_count != words[6]:
        raise PackageError("Active/deleted vertex flags disagree with the TRI header")
    _notify(on_progress, "face_and_vertex_flags_validated", 0.2)

    reference_words = np.asarray(edges[:, 2:4]) & FACE_MASK
    valid_reference_mask = reference_words != NO_FACE
    referenced_faces = reference_words[valid_reference_mask]
    if referenced_faces.size and int(referenced_faces.max()) >= face_count:
        raise PackageError("EDG contains a face reference outside the allocated TRI range")
    references_per_face = np.bincount(referenced_faces.astype(np.int64), minlength=face_count)
    if np.any(references_per_face[~active_face_mask] != 0):
        raise PackageError("EDG references a face marked inactive in TRI")
    if np.any(references_per_face[active_face_mask] != 3):
        bad = int(np.flatnonzero(active_face_mask & (references_per_face != 3))[0])
        raise PackageError(f"Active face {bad} does not have exactly three incident edge references")

    edge_ref_count = valid_reference_mask.sum(axis=1)
    if np.any(edge_ref_count > 2):
        bad = int(np.flatnonzero(edge_ref_count > 2)[0])
        raise PackageError(f"EDG record {bad} is incident to more than two faces")
    active_edge_ids = np.flatnonzero(edge_ref_count > 0).astype(np.int32, copy=False)
    boundary_count = int(np.count_nonzero(edge_ref_count == 1))
    interior_count = int(np.count_nonzero(edge_ref_count == 2))
    # Header word 7 matched the boundary-edge count in both observed packages.
    if boundary_count != words[7]:
        raise PackageError("Boundary-edge count disagrees with the observed TRI header field")

    active_endpoints = np.asarray(edges[active_edge_ids, :2])
    if active_endpoints.size and int(active_endpoints.max()) >= vertex_count:
        raise PackageError("Active EDG record references a vertex outside the allocated VRT range")

    edge_flat = np.broadcast_to(np.arange(edge_count, dtype=np.int32)[:, None], (edge_count, 2))[valid_reference_mask]
    face_flat = reference_words[valid_reference_mask].astype(np.int32, copy=False)
    order = np.argsort(face_flat, kind="stable")
    ordered_faces = face_flat[order]
    expected_faces = np.repeat(active_face_ids, 3)
    if not np.array_equal(ordered_faces, expected_faces):
        raise PackageError("EDG active-face references are not a complete, consistent table")
    incident_edges = edge_flat[order].reshape((-1, 3))
    del edge_flat, face_flat, order, ordered_faces, expected_faces, reference_words, referenced_faces
    _notify(on_progress, "edge_references_validated", 0.5)

    pointer_edges = (face_words[active_face_ids] >> 1).astype(np.int64, copy=False)
    if pointer_edges.size and int(pointer_edges.max()) >= edge_count:
        raise PackageError("TRI face pointer references an edge outside the allocated EDG range")
    if not np.any(incident_edges == pointer_edges[:, None], axis=1).all():
        raise PackageError("A TRI face pointer does not reference one of its incident edges")

    face_edge_vertices = np.asarray(edges[incident_edges, :2])
    if face_edge_vertices.size and int(face_edge_vertices.max()) >= vertex_count:
        raise PackageError("Incident EDG record references a vertex outside the allocated VRT range")
    a = face_edge_vertices[:, 0, 0].astype(np.int32, copy=False)
    b = face_edge_vertices[:, 0, 1].astype(np.int32, copy=False)
    x, y = face_edge_vertices[:, 1, 0], face_edge_vertices[:, 1, 1]
    px, py = face_edge_vertices[:, 2, 0], face_edge_vertices[:, 2, 1]
    if np.any(a == b):
        raise PackageError("An active TRI face contains a zero-length edge")
    x_is_old = (x == a) | (x == b)
    y_is_old = (y == a) | (y == b)
    if np.any(x_is_old == y_is_old):
        raise PackageError("The three incident edges do not form a three-vertex cycle")
    c = np.where(x_is_old, y, x).astype(np.int32, copy=False)
    old_vertex = np.where(x_is_old, x, y)
    other_old = np.where(old_vertex == a, b, a)
    closes_cycle = ((px == c) & (py == other_old)) | ((py == c) & (px == other_old))
    if not np.all(closes_cycle):
        raise PackageError("The three incident edges do not close into a triangle")
    face_vertices = np.column_stack((a, b, c)).astype(np.int32, copy=False)
    if np.any(
        (face_vertices[:, 0] == face_vertices[:, 1])
        | (face_vertices[:, 1] == face_vertices[:, 2])
        | (face_vertices[:, 2] == face_vertices[:, 0])
    ):
        raise PackageError("An active TRI face does not contain three distinct vertices")

    used_vertex_mask = np.zeros(vertex_count, dtype=np.bool_)
    used_vertex_mask[face_vertices.ravel()] = True
    if np.any(deleted_vertex_mask[used_vertex_mask]):
        raise PackageError("An active face references a vertex marked inactive in VRT")
    used_vertex_count = int(np.count_nonzero(used_vertex_mask))

    # Exact zero in projected XY is diagnosed and excluded from interpolation.
    # Chunked access keeps peak working memory bounded on large packages.
    face_area = np.empty(active_face_ids.size, dtype=np.float64)
    chunk_size = 250_000
    for start in range(0, active_face_ids.size, chunk_size):
        stop = min(start + chunk_size, active_face_ids.size)
        ids = face_vertices[start:stop]
        p0 = np.asarray(vertices[ids[:, 0], :2], dtype=np.float64)
        p1 = np.asarray(vertices[ids[:, 1], :2], dtype=np.float64)
        p2 = np.asarray(vertices[ids[:, 2], :2], dtype=np.float64)
        cross = (p1[:, 0] - p0[:, 0]) * (p2[:, 1] - p0[:, 1]) - (p1[:, 1] - p0[:, 1]) * (p2[:, 0] - p0[:, 0])
        face_area[start:stop] = np.abs(cross) / 2.0
    zero_rows = np.flatnonzero(face_area == 0.0)
    valid_rows = np.flatnonzero(face_area > 0.0).astype(np.int32, copy=False)

    # EDG word 8 is only a provisional linework candidate marker on this sample.
    candidate_mask = (edge_ref_count > 0) & (edges[:, 8] != 0)
    candidate_edge_ids = np.flatnonzero(candidate_mask).astype(np.int32, copy=False)
    candidate_edge_vertices = np.asarray(edges[candidate_edge_ids, :2]).astype(np.int32, copy=False)
    candidate_edge_markers = np.asarray(edges[candidate_edge_ids, 8]).astype(np.uint32, copy=False)

    _check_cancel(cancel)
    result = TriangleSurface(
        tri_path=path.resolve(), origin=origin, unit_label=unit_label, unit_code=unit_code,
        header_words=words, vertices_local=vertices, face_vertices=face_vertices,
        face_ids=active_face_ids, face_area_xy=face_area, valid_face_rows=valid_rows,
        zero_area_face_ids=active_face_ids[zero_rows].astype(np.int32, copy=False),
        edge_count=edge_count, active_edge_count=int(active_edge_ids.size),
        boundary_edge_count=boundary_count, interior_edge_count=interior_count,
        allocated_vertex_count=vertex_count, active_vertex_count=vertex_count-deleted_vertex_count,
        used_vertex_count=used_vertex_count, candidate_edge_ids=candidate_edge_ids,
        candidate_edge_vertex_ids=candidate_edge_vertices, candidate_edge_markers=candidate_edge_markers,
    )
    _notify(on_progress, "package_ready", 1.0)
    return result
