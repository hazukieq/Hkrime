"""Locations of private, frozen device fixtures. Importing never generates data."""
import os
from pathlib import Path

FIXTURE = Path(os.environ.get('HKRIME_FIXTURE',
    str(Path(os.environ.get('XDG_DATA_HOME', str(Path.home() / '.local/share'))) / 'hkrime-test-data/current')))
DATA_DIR = os.environ.get('HKRIME_REAL_DATA',
    str(FIXTURE / 'data') if (FIXTURE / 'data').is_dir() else '/tmp/hkrime-real-data')
