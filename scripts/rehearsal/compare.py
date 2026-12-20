"""Compare completed Phase 9-B logs. Physical sizes and elapsed times are deliberately OS-specific."""
import json
from pathlib import Path

from run import CASES, require


def summary(path):
    result = {}
    boundaries = []
    product = []
    for line in path.read_text(encoding='utf8',errors='replace').splitlines():
        if line.startswith('BOUNDARY '):
            boundaries.append(line)
        if line.startswith('PRODUCT '):
            product.append(line)
        if not line.startswith('REHEARSAL '):
            continue
        row = json.loads(line.split(' ',1)[1])
        key = (row['id'],row['origin'],row['case'])
        require(key not in result and row['result']=='PASS' and row['delta']==[0,0,0], 'failed/repeated')
        result[key] = [row[k] for k in ('ledger','subtotal','unknown','external','delta')]
    require(set(result) == {(n,str(v),c) for n in CASES for v,c in CASES[n]}, 'incomplete')
    require(len(set(boundaries)) == len(boundaries) == 16 and len(product) == 2, 'missing controls')
    print(path.name, 'scenarios', len(CASES), 'images', len(result), 'boundaries',len(boundaries),
          'product', len(product))
    return result, sorted(boundaries), sorted(product)


if __name__ == '__main__':
    require(summary(Path('target/rehearsal.log')) == summary(Path('target/rl.log')), 'different observation')
    print('MATCH')
