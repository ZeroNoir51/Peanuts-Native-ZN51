"""pack.py <stage dir> <platform> <version>: package.json, and the module's checksum in the manifest"""
import hashlib, json, os, sys
stage, platform, version = sys.argv[1:]
path = os.path.join(stage, 'dualscreen', 'manifest.json')
m = json.load(open(path, encoding='utf-8'))
so = f'modules/{platform}/{m["title_id"]}.so'
m['module']['libraries'] = {platform: {'path': so, 'sha256': hashlib.sha256(open(os.path.join(stage, 'dualscreen', so), 'rb').read()).hexdigest()}}
json.dump(m, open(path, 'w', encoding='utf-8'), separators=(',', ':'))
json.dump({'format': 1, 'type': 'dual-screen-mod', 'title_id': m['title_id'], 'name': 'FINAL FANTASY VII', 'version': version,
           'requires_module': True, 'module': m['module'], 'min_runtime': m['min_runtime']},
          open(os.path.join(stage, 'package.json'), 'w', encoding='utf-8'), indent=1)
