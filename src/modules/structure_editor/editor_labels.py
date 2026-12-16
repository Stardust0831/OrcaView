"""Presentation-only names. Template IDs, custom names and saved choices stay unchanged."""
from functools import lru_cache

from core.elements import ELEMENTS
from core.i18n import get_language, tr
from . import fragment_catalog


_SHAPES = {
    "bare": "裸原子",
    "terminal": "单键",
    "linear": "直线形",
    "bent_109": "弯曲109°",
    "bent_120": "弯曲120°",
    "trigonal_planar": "平面三角",
    "trigonal_pyramidal": "三角锥",
    "tetrahedral": "四面体",
    "square_planar": "平面正方",
    "trigonal_bipyramidal": "三角双锥",
    "square_pyramidal": "四方锥",
    "octahedral": "八面体",
    "t_shaped": "T形",
    "seesaw": "跷跷板",
    "pentagonal_bipyramidal": "五角双锥",
    "bent_90": "直角形",
    "pentagonal_planar": "平面五边",
    "trigonal_prismatic": "三棱柱",
    "pentagonal_pyramidal": "五角锥",
    "capped_octahedral": "帽八面体",
    "square_antiprismatic": "四方反棱柱",
    "cubic": "立方体",
    "single_triple": "单键＋三键",
    "two_double": "两个双键",
    "two_single_double": "平面双键",
    "single_aromatic": "芳香碳",
    "terminal_triple": "末端三键",
    "single_double_pair": "单键＋双键",
    "aromatic_pair": "芳香氮",
    "pyramidal_n": "三角锥",
    "terminal_oxygen": "末端双键",
    "bent_oxygen": "弯曲形"
}

_ELEMENT_NAMES = (
    "Hydrogen Helium Lithium Beryllium Boron Carbon Nitrogen Oxygen Fluorine Neon "
    "Sodium Magnesium Aluminium Silicon Phosphorus Sulfur Chlorine Argon Potassium Calcium "
    "Scandium Titanium Vanadium Chromium Manganese Iron Cobalt Nickel Copper Zinc "
    "Gallium Germanium Arsenic Selenium Bromine Krypton Rubidium Strontium Yttrium Zirconium "
    "Niobium Molybdenum Technetium Ruthenium Rhodium Palladium Silver Cadmium Indium Tin "
    "Antimony Tellurium Iodine Xenon Caesium Barium Lanthanum Cerium Praseodymium Neodymium "
    "Promethium Samarium Europium Gadolinium Terbium Dysprosium Holmium Erbium Thulium Ytterbium "
    "Lutetium Hafnium Tantalum Tungsten Rhenium Osmium Iridium Platinum Gold Mercury "
    "Thallium Lead Bismuth Polonium Astatine Radon Francium Radium Actinium Thorium "
    "Protactinium Uranium Neptunium Plutonium Americium Curium"
).split()


def shape_name(key):
    return tr(_SHAPES.get(key, key))


def element_name(symbol):
    atom = ELEMENTS[symbol]
    if get_language() == "en_US":
        return _ELEMENT_NAMES[atom["z"] - 1]
    return atom["name"]


def fragment_name(entry):
    if get_language() == "en_US" and not getattr(entry, "custom", False) and entry.en:
        return entry.en
    return entry.name


@lru_cache(maxsize=1)
def _builtin_entries():
    return {entry.key: entry for entry in fragment_catalog.all_entries()}


def active_fragment_name(vc):
    name = getattr(vc, "_active_ring", "")
    key = getattr(vc, "_active_ring_key", None)
    entry = _builtin_entries().get(key) if key else fragment_catalog.find_by_name(name)
    return fragment_name(entry) if entry and entry.name == name else name
