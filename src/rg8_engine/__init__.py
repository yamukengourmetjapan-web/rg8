"""RG8 P1/P2 reference geometry engine (not the Android application)."""

from .tri_reader import ImportCancelled, PackageError, TriangleSurface, load_triangle_package
from .geometry import (
    Comparison, ComparisonLabel, EvaluationState, GradeMode, GridIndex, PointSample,
    Profile, SectionConflictError, compare_elevations, sample_surface, section_profile,
)
from .linework import LineReferenceNetwork, ReferenceChoice, SectionStation, build_reference_network

__all__ = [
    "Comparison", "ComparisonLabel", "EvaluationState", "GradeMode", "GridIndex",
    "ImportCancelled", "LineReferenceNetwork", "PackageError", "PointSample", "Profile",
    "ReferenceChoice", "SectionConflictError", "SectionStation", "TriangleSurface",
    "build_reference_network", "compare_elevations", "load_triangle_package",
    "sample_surface", "section_profile",
]
