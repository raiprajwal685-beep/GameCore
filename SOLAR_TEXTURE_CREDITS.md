# Solar System texture credits

The Solar System overlay downloads and bundles its texture maps during the Android build. The resulting APK keeps the maps locally; the overlay does not fetch imagery at runtime.

## Planet and Saturn-ring maps

Source: [Solar System Scope — Textures](https://www.solarsystemscope.com/textures/)

The Sun, Mercury, Venus, Earth, Mars, Jupiter, Saturn, Uranus, Neptune and Saturn-ring maps are distributed under **Creative Commons Attribution 4.0 International (CC BY 4.0)**. The source notes that its maps are based on NASA spacecraft imagery and elevation data, with some color tuning and gap filling.

Attribution: Solar System Scope, https://www.solarsystemscope.com/textures/, CC BY 4.0.

## Major satellite maps

Moon, Phobos, Deimos, Io, Europa, Ganymede, Callisto, Titan and Triton maps are sourced from the texture collection documented by [Tarasteed/SpaceObjects](https://github.com/Tarasteed/SpaceObjects). Its README attributes these satellite maps to NASA/USGS mission imagery (including LRO, MESSENGER, Voyager, Galileo and Cassini). NASA/USGS imagery is generally public domain; the source repository's README is retained as the provenance record.

Source file collection: https://github.com/Tarasteed/SpaceObjects/tree/master/public/textures

## Scope note

The current source collection provides dedicated global maps for the nine satellites listed above. Other moons in GameCore's selection remain rendered with the existing shaded fallback until suitable global maps are available; no unrelated moon image is presented as an authentic map.


## Dwarf planet textures

- Pluto: NASA New Horizons global color mosaic (PIA11707), credited to NASA/JHUAPL/SwRI. This is spacecraft-derived surface imagery.
- Eris, Haumea and Makemake: Solar System Scope fictional equirectangular surface maps, CC BY 4.0. These are artistic visualizations informed by limited observational data, not actual close-range surface photographs or complete mapped terrain.
- All four source images are converted to WebP at build time with the source pixel dimensions retained.
