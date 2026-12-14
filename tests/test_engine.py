from __future__ import annotations

import struct
from pathlib import Path

import numpy as np
import pytest

from rg8_engine.geometry import (
    ComparisonLabel, EvaluationState, GradeMode, GridIndex, PointSample,
    SectionConflictError, compare_elevations, sample_surface, section_profile,
)
from rg8_engine.linework import build_reference_network
from rg8_engine.tri_reader import MAGIC, PackageError, load_triangle_package


ORIGIN = (235900.0, 9873500.0, 0.0)
SENTINEL = 0xFFFFFFFF


def write_fixture(base: Path, vertices, faces, *, marked_edges=(), origin=ORIGIN, unit=b"Metres"):
    """Write a labelled synthetic binary fixture matching the inferred test layout."""
    base.parent.mkdir(parents=True, exist_ok=True)
    tri_path = Path(str(base) + ".tri")
    points = np.asarray(vertices, dtype=np.float32)
    face_list = [tuple(int(i) for i in face) for face in faces]
    edge_map = {}
    face_edge_lists = []
    for face_id, face in enumerate(face_list):
        ids = []
        for a, b in ((face[0], face[1]), (face[1], face[2]), (face[2], face[0])):
            key = tuple(sorted((a, b)))
            if key not in edge_map:
                edge_map[key] = len(edge_map)
            ids.append(edge_map[key])
        face_edge_lists.append(ids)

    edge_records = np.full((len(edge_map), 9), SENTINEL, dtype="<u4")
    for (a, b), edge_id in edge_map.items():
        edge_records[edge_id, 0:2] = (a, b)
    slots = [2] * len(edge_map)
    for face_id, edge_ids in enumerate(face_edge_lists):
        for edge_id in edge_ids:
            slot = slots[edge_id]
            if slot > 3:
                raise AssertionError("fixture edge has more than two incident faces")
            edge_records[edge_id, slot] = face_id
            slots[edge_id] += 1

    edge_records[:, 8] = 0
    marked = {tuple(sorted(pair)) for pair in marked_edges}
    for pair, edge_id in edge_map.items():
        if pair in marked:
            edge_records[edge_id, 8] = 42

    face_pointers = np.asarray([edge_ids[0] << 1 for edge_ids in face_edge_lists], dtype="<u4")
    boundary_count = sum(slot == 3 for slot in slots)
    header = bytearray(104)
    header[:8] = MAGIC
    struct.pack_into("<3d", header, 8, *origin)
    unit_bytes = unit[:16].ljust(16, b" ")
    header[32:48] = unit_bytes
    words = (0, len(face_list), len(edge_map), len(points), 0, 0, 0, boundary_count, 1, 0xFFFFFFFF)
    struct.pack_into("<10I", header, 64, *words)
    tri_path.write_bytes(bytes(header) + face_pointers.tobytes())
    edge_records.tofile(Path(str(tri_path) + ".edg"))
    vrt = np.zeros((len(points), 4), dtype="<f4")
    vrt[:, :3] = points
    vrt.tofile(Path(str(tri_path) + ".vrt"))
    return tri_path


def plane_fixture(tmp_path):
    # z = 10 + 2x + 3y, represented by two original triangles.
    vertices = [
        (0, 0, 10), (2, 0, 14), (2, 2, 20), (0, 2, 16),
    ]
    return write_fixture(tmp_path / "plane", vertices, [(0, 1, 2), (0, 2, 3)])


def sample(z):
    return PointSample(EvaluationState.AVAILABLE, elevation_m=z)


def test_reader_reconstructs_original_fixture_and_origin(tmp_path):
    path = plane_fixture(tmp_path)
    surface = load_triangle_package(path)
    assert surface.active_face_count == 2
    assert surface.valid_face_count == 2
    assert surface.used_vertex_count == 4
    assert surface.origin == ORIGIN
    assert surface.unit_label == "Metres"
    assert tuple(surface.face_vertices.shape) == (2, 3)
    assert surface.zero_area_face_ids.size == 0
    assert surface.global_vertex(0) == (235900.0, 9873500.0, 10.0)


def test_reader_reports_missing_component_and_bad_reference(tmp_path):
    path = plane_fixture(tmp_path)
    edge_path = Path(str(path) + ".edg")
    saved = edge_path.read_bytes()
    edge_path.unlink()
    with pytest.raises(PackageError, match="missing"):
        load_triangle_package(path)
    edge_path.write_bytes(saved)

    edges = np.fromfile(edge_path, dtype="<u4").reshape((-1, 9))
    edges[0, 2] = 1000
    edges.tofile(edge_path)
    with pytest.raises(PackageError, match="outside the allocated TRI range"):
        load_triangle_package(path)


def test_reader_rejects_unknown_signature_or_unit(tmp_path):
    path = plane_fixture(tmp_path)
    raw = bytearray(path.read_bytes())
    raw[0:8] = b"UNKNOWN!"
    path.write_bytes(raw)
    with pytest.raises(PackageError, match="Unsupported TRI signature"):
        load_triangle_package(path)

    path = plane_fixture(tmp_path / "other")
    raw = bytearray(path.read_bytes())
    raw[32:48] = b"Furlongs        "
    path.write_bytes(raw)
    with pytest.raises(PackageError, match="Unsupported or missing TRI unit"):
        load_triangle_package(path)


def test_interpolation_inside_edge_vertex_shared_edge_and_outside(tmp_path):
    surface = load_triangle_package(plane_fixture(tmp_path))
    index = GridIndex(surface, cell_size_m=1.0)
    x0, y0 = ORIGIN[:2]
    assert sample_surface(surface, index, x0 + 1.0, y0 + 0.5).elevation_m == pytest.approx(13.5)
    assert sample_surface(surface, index, x0, y0).elevation_m == pytest.approx(10.0)
    # Shared diagonal is represented by both faces and must yield one elevation.
    shared = sample_surface(surface, index, x0 + 1.0, y0 + 1.0)
    assert shared.state == EvaluationState.AVAILABLE
    assert shared.elevation_m == pytest.approx(15.0)
    assert len(shared.face_ids) == 2
    assert sample_surface(surface, index, x0 + 4.0, y0 + 1.0).state == EvaluationState.DATA_UNAVAILABLE


def test_overlap_with_different_elevations_is_conflict(tmp_path):
    vertices = [
        (0, 0, 10), (2, 0, 10), (0, 2, 10),
        (0, 0, 15), (2, 0, 15), (0, 2, 15),
    ]
    path = write_fixture(tmp_path / "overlap", vertices, [(0, 1, 2), (3, 4, 5)])
    surface = load_triangle_package(path)
    result = sample_surface(surface, GridIndex(surface), ORIGIN[0] + 0.5, ORIGIN[1] + 0.5)
    assert result.state == EvaluationState.SURFACE_CONFLICT
    assert len(result.face_ids) == 2


def test_zero_xy_area_face_is_reported_and_not_sampled(tmp_path):
    path = write_fixture(tmp_path / "degenerate", [(0, 0, 1), (1, 0, 2), (2, 0, 3)], [(0, 1, 2)])
    surface = load_triangle_package(path)
    assert surface.active_face_count == 1
    assert surface.valid_face_count == 0
    assert surface.zero_area_face_ids.tolist() == [0]
    assert sample_surface(surface, GridIndex(surface), ORIGIN[0] + 0.5, ORIGIN[1]).state == EvaluationState.DATA_UNAVAILABLE


@pytest.mark.parametrize(
    ("dz", "mode", "expected"),
    [
        (0.0, GradeMode.CUT, ComparisonLabel.ON_GRADE),
        (0.10, GradeMode.CUT, ComparisonLabel.ON_GRADE),
        (-0.10, GradeMode.FILL, ComparisonLabel.ON_GRADE),
        (-0.100001, GradeMode.CUT, ComparisonLabel.OVERCUT),
        (0.100001, GradeMode.CUT, ComparisonLabel.UNDERCUT),
        (0.100001, GradeMode.FILL, ComparisonLabel.OVERFILL),
        (-0.100001, GradeMode.FILL, ComparisonLabel.UNDERFILL),
        (0.2, None, ComparisonLabel.ABOVE_DESIGN),
        (-0.2, None, ComparisonLabel.BELOW_DESIGN),
    ],
)
def test_dz_sign_modes_and_tolerance(dz, mode, expected):
    result = compare_elevations(sample(100.0), sample(100.0 + dz), mode=mode)
    assert result.state == EvaluationState.AVAILABLE
    assert result.label == expected
    assert result.dz_m == pytest.approx(dz)


def test_comparison_propagates_missing_and_conflict():
    missing = PointSample(EvaluationState.DATA_UNAVAILABLE)
    conflict = PointSample(EvaluationState.SURFACE_CONFLICT, detail="overlap")
    assert compare_elevations(sample(1), missing).state == EvaluationState.DATA_UNAVAILABLE
    assert compare_elevations(sample(1), conflict).state == EvaluationState.SURFACE_CONFLICT


def test_section_retains_profile_vertex_and_uses_requested_world_line(tmp_path):
    surface = load_triangle_package(plane_fixture(tmp_path))
    profile = section_profile(
        surface, GridIndex(surface, cell_size_m=1.0),
        (ORIGIN[0] + 1.0, ORIGIN[1] + 1.0), (0.0, 1.0), half_length_m=1.0,
    )
    assert profile.center_xy_m == (ORIGIN[0] + 1.0, ORIGIN[1] + 1.0)
    assert len(profile.segments) == 1
    points = profile.segments[0]
    assert [p.station_m for p in points] == pytest.approx([-1.0, 0.0, 1.0])
    assert [p.elevation_m for p in points] == pytest.approx([12.0, 15.0, 18.0])


def test_section_keeps_data_gap_as_disconnected_segments(tmp_path):
    vertices = [
        (0, 0, 1), (2, 0, 3), (0, 2, 5),
        (5, 0, 7), (7, 0, 9), (5, 2, 11),
    ]
    path = write_fixture(tmp_path / "gap", vertices, [(0, 1, 2), (3, 4, 5)])
    surface = load_triangle_package(path)
    profile = section_profile(
        surface, GridIndex(surface, cell_size_m=1.0),
        (ORIGIN[0] + 3.5, ORIGIN[1]), (1.0, 0.0), half_length_m=5.0,
    )
    assert len(profile.segments) == 2
    assert [p.station_m for p in profile.segments[0]] == pytest.approx([-3.5, -1.5])
    assert [p.station_m for p in profile.segments[1]] == pytest.approx([1.5, 3.5])


def test_section_detects_overlapping_different_profiles(tmp_path):
    vertices = [
        (0, 0, 1), (2, 0, 1), (0, 2, 1),
        (0, 0, 2), (2, 0, 2), (0, 2, 2),
    ]
    surface = load_triangle_package(write_fixture(tmp_path / "profile_overlap", vertices, [(0, 1, 2), (3, 4, 5)]))
    with pytest.raises(SectionConflictError):
        section_profile(
            surface, GridIndex(surface), (ORIGIN[0] + 0.5, ORIGIN[1] + 0.5),
            (1.0, 0.0), half_length_m=0.4,
        )


def test_native_line_network_makes_30m_stations_and_perpendicular_sections(tmp_path):
    vertices = [
        (0, 0, 0), (35, 0, 0), (70, 0, 0),
        (0, 1, 1), (35, 1, 1), (70, 1, 1),
    ]
    faces = [(0, 1, 4), (0, 4, 3), (1, 2, 5), (1, 5, 4)]
    path = write_fixture(tmp_path / "line", vertices, faces, marked_edges=[(0, 1), (1, 2)])
    surface = load_triangle_package(path)
    network = build_reference_network(surface)
    stations = network.section_stations(30.0)
    assert [s.chain_station_m for s in stations] == pytest.approx([0.0, 30.0, 60.0])
    assert all(s.section_direction_xy == pytest.approx((0.0, 1.0)) for s in stations)
    near = network.closest(ORIGIN[0] + 20, ORIGIN[1] + 0.3)
    assert near.state == "RESOLVED"
    assert near.selected.distance_m == pytest.approx(0.3)
    assert near.section_direction_xy == pytest.approx((0.0, 1.0))


def test_branch_requires_explicit_reference_choice(tmp_path):
    vertices = [
        (0, 0, 0), (5, 0, 0), (0, 5, 0), (-5, 0, 0),
    ]
    faces = [(0, 1, 2), (0, 2, 3), (0, 3, 1)]
    path = write_fixture(tmp_path / "branch", vertices, faces, marked_edges=[(0, 1), (0, 2), (0, 3)])
    network = build_reference_network(load_triangle_package(path))
    result = network.closest(ORIGIN[0], ORIGIN[1])
    assert result.state == "AMBIGUOUS"
    assert len(result.choices) >= 3
    chosen = network.closest(ORIGIN[0], ORIGIN[1], selected_edge_id=result.choices[0].edge_id)
    assert chosen.state == "RESOLVED"

def test_classification_uses_unrounded_dz():
    result = compare_elevations(sample(100.0), sample(100.1004), mode=GradeMode.CUT)
    assert round(result.dz_m, 2) == 0.10
    assert result.label == ComparisonLabel.UNDERCUT


def test_large_face_uses_grid_overflow_candidates(tmp_path):
    path = write_fixture(tmp_path / "large_face", [(0, 0, 1), (1000, 0, 1), (0, 1000, 1)], [(0, 1, 2)])
    surface = load_triangle_package(path)
    index = GridIndex(surface, cell_size_m=1.0, max_cells_per_triangle=64)
    result = sample_surface(surface, index, ORIGIN[0] + 200.0, ORIGIN[1] + 200.0)
    assert index.overflow_ids.size == 1
    assert result.state == EvaluationState.AVAILABLE
    assert result.elevation_m == pytest.approx(1.0)


def test_sharp_corner_needs_reference_selection_for_local_section(tmp_path):
    vertices = [
        (0, 0, 0), (5, 0, 0), (5, 5, 0), (10, 5, 0),
        (0, 1, 1), (5, 1, 1), (5, 6, 1), (10, 6, 1),
    ]
    faces = [(0, 1, 5), (0, 5, 4), (1, 2, 6), (1, 6, 5), (2, 3, 7), (2, 7, 6)]
    path = write_fixture(tmp_path / "corner", vertices, faces, marked_edges=[(0, 1), (1, 2), (2, 3)])
    network = build_reference_network(load_triangle_package(path))
    chain = network.chains[0]
    stations = network.section_stations(5.0)
    corner = next(station for station in stations if station.chain_id == chain.chain_id and station.chain_station_m == 5.0)
    assert corner.center_xy_m == pytest.approx((ORIGIN[0] + 5.0, ORIGIN[1]))
    assert corner.tangent_xy is None
    assert corner.section_direction_xy is None
    assert corner.needs_selection
    nearest = network.closest(ORIGIN[0] + 5.0, ORIGIN[1])
    assert nearest.state == "AMBIGUOUS"
    selected = network.closest(ORIGIN[0] + 5.0, ORIGIN[1], selected_edge_id=nearest.choices[0].edge_id)
    assert selected.state == "RESOLVED"