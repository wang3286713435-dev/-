"""Merge the panel's COS expiration rule into a previously exported JSON configuration.

This command operates exclusively on files and never changes a storage bucket.
"""
import argparse
import json
from pathlib import Path


RULE = {'ID': 'zhuoyu-viewer-panel-30-days', 'Status': 'Enabled',
        'Filter': {'Prefix':'viewer-preview/panel/'}, 'Expiration': {'Days':30}}


def merge_rules(configuration):
    if not isinstance(configuration, dict) or 'Rule' not in configuration:
        raise ValueError('请提供完整的 COS 生命周期配置；无规则时使用 {"Rule":[]}')
    rules = configuration['Rule']
    if not isinstance(rules,list):
        raise ValueError('COS Rule 应为数组')
    for entry in rules:
        if entry.get('ID') == RULE['ID']:
            # COS XML reads leaf values as strings, even when written as integers.
            if (entry.get('Status') == RULE['Status'] and entry.get('Filter') == RULE['Filter']
                    and str(entry.get('Expiration',{}).get('Days')) == '30' and entry.keys() == RULE.keys()):
                return configuration
            raise ValueError('同名规则内容不一致，请核对桶中现有规则')
    return {**configuration, 'Rule': [*rules, RULE]}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('existing',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    merged=merge_rules(json.loads(args.existing.read_text()))
    with args.output.open('x') as handle:
        json.dump(merged,handle,indent=2,ensure_ascii=False)
        handle.write('\n')
