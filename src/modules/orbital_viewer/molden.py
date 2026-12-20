"""Backward-compatible public API for the shared streaming reader."""
from core.molden import (Atom, Shell, Molden, Orbital, MoldenError, UnsupportedShell,
                            BOHR_TO_ANG, SHELL_LETTERS, frontier_window_indices,
                            parse_molden, parse_molden_text, _index_records)
