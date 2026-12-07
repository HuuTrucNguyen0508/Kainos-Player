#!/usr/bin/env python3
"""Run with flock -x /tmp/kainos-perf.lock. Real engine, raw rendered PCM, no sound device.
Requires precompiled jvmTest classes (build them under the shared lock first).
"""
import argparse, json, math, os, pathlib, subprocess as S
import numpy as np
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=pathlib.Path,required=True);a=p.parse_args()
a.out.mkdir(exist_ok=False,parents=True)
root=pathlib.Path(__file__).resolve().parents[2]
S.run(['uptime'],check=True)
for pair in ['same']:
    for k in range(3):
        rate=96000 if pair=='mixed' and k==1 else 44100
        S.run(['ffmpeg','-v','error','-f','lavfi','-i',f'sine=frequency=441:sample_rate={rate}:duration=2',
               '-c:a','flac',str(a.out/f'{pair}-{k}.flac')],check=True)
# Deliberately use the project's test runner: its exit code is checked without a pipe.
with (a.out/'run.log').open('w') as log:
    result=S.run(['./gradlew',':core:playback:jvmTest','--tests','*GaplessPcmTest','--rerun-tasks','--console=plain'],cwd=root,
                 env={**os.environ,'JAVA_HOME':str(pathlib.Path.home()/'.jdks/temurin-17'),'KAINOS_GAPLESS_PCM':str(a.out.resolve())},stdout=log,stderr=S.STDOUT)
if result.returncode: raise SystemExit(f'Gradle failed ({result.returncode}); see {a.out}/run.log')
rows = []
for pair in ['same']:
    tracks = [
        np.frombuffer(S.check_output(['ffmpeg', '-v', 'error', '-i', str(a.out/f'{pair}-{k}.flac'),
                                     '-f', 's16le', '-']), dtype='<i2').astype(float)
        for k in range(2)
    ]
    first, second = tracks
    for k in range(10):
        pcm = np.fromfile(a.out/f'{pair}-{k}.raw', dtype='<i2').astype(float)
        # mpv may seek one sample before 500 ms. Identify the start from the first period
        # of decoded audio, then require every remaining sample, including the join.
        start = next((frame for frame in (22050, 22049)
                      if np.max(np.abs(pcm[:100] - first[frame:frame+100])) <= 2), None)
        assert start is not None, (pair, k, 'unexpected seek position')
        boundary = len(first) - start
        reference = np.concatenate((first[start:], second))
        assert len(pcm) == len(reference), (pair, k, len(pcm), len(reference))
        residual = np.abs(pcm - reference)
        error = float(np.max(residual[boundary-200:boundary+200]))
        max_error = float(np.max(residual))
        assert max_error == 0, (pair, k, max_error)
        rows.append(dict(pair=pair, run=k, boundary=boundary, pcm_samples=len(pcm),
                         seek_frame=start, join_max_error_lsb=error, max_error_lsb=max_error))
(a.out/'results.json').write_text(json.dumps(rows, indent=2))
print(json.dumps(rows, indent=2))
