"""Read a local order JSONL snapshot and compare daily OR/AND identities.

Run with PYTHONPATH=crawler-consumer. This script never changes the database.
Reference JSON is an array of {user_group, product_host, merchant_order_num}.
"""
import argparse
import json
from pathlib import Path
from consumers.order_ip_card_identity import daily_ip_card_groups, normalize_customer_ip, anchored_24h_ip_card_groups, absolute_order_time, BUSINESS_TIMEZONE

def identity(r):
    return (str(r.get('user_group') or '').upper(),str(r.get('product_host') or '').strip().lower().removeprefix('www.'),str(r.get('merchant_order_num') or ''))

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('snapshot',type=Path)
    parser.add_argument('--reference',type=Path)
    parser.add_argument('--channel',default='StrangerPay')
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--window',choices=('day','24h'),default='day')
    parser.add_argument('--start-date')
    parser.add_argument('--end-date')
    args=parser.parse_args()
    rows=[json.loads(line) for line in args.snapshot.read_text(encoding='utf-8-sig').splitlines() if line.strip()]
    reference={identity(r) for r in json.loads(args.reference.read_text(encoding='utf-8'))} if args.reference else set()
    special=[r for r in rows if r.get('payment_channel')==args.channel and r.get('user_group') in ('A','B') and r.get('admin_name')]
    source=[r for r in special if str(r.get('card_number') or '').strip().startswith('4')]
    results=[]
    def in_period(row):
        day=absolute_order_time(row).astimezone(BUSINESS_TIMEZONE).date().isoformat()
        return (not args.start_date or day>=args.start_date) and (not args.end_date or day<=args.end_date)
    for platform_valid in (False,True):
      for selection_order in ('VISA_FIRST','DEDUPE_FIRST'):
        population=source if selection_order=='VISA_FIRST' else special
        candidates=[r for r in population if not platform_valid or r.get('is_valid')==0]
        scopes=((True,True),) if args.window=='24h' else ((True,False),(False,False),(True,True))
        for within_site,within_merchant in scopes:
            for mode in ('OR','AND'):
                groups=anchored_24h_ip_card_groups(candidates,mode) if args.window=='24h' else daily_ip_card_groups(candidates,mode,within_site=within_site,within_merchant=within_merchant)
                if selection_order=='DEDUPE_FIRST':
                    groups=[g for g in groups if str(g[0].get('card_number') or '').strip().startswith('4')]
                groups=[g for g in groups if in_period(g[0])]
                selected=[group[0] for group in groups]; keys={identity(r) for r in selected}
                # A reference merchant may survive in a group even when its earliest
                # representative belongs to another merchant. Report both measures.
                represented=sum(any(identity(r) in reference for r in group) for group in groups)
                results.append(dict(mode=mode,scope='24h/group/site/merchant' if args.window=='24h' else 'day/group/site/merchant' if within_merchant else 'day/group/site' if within_site else 'day/group',platform_valid_filter=platform_valid,selection_order=selection_order,
                    candidates=len(candidates),deduplicated_orders=len(groups),selected_merchants=len(keys),
                    matching_merchants=len(keys&reference),extra_merchants=len(keys-reference),missing_merchants=len(reference-keys),
                    groups_containing_reference=represented,selected_order_ids=[dict(id=r['id'],user_group=r['user_group']) for r in selected],
                    extra_orders=[dict(user_group=g,product_host=h,merchant_order_num=m) for g,h,m in sorted(keys-reference)],
                    missing_orders=[dict(user_group=g,product_host=h,merchant_order_num=m) for g,h,m in sorted(reference-keys)]))
    summary=dict(snapshot_rows=len(rows),special_visa_rows=len(source),missing_ip=sum(not normalize_customer_ip(r.get('customer_ip')) for r in source),missing_ip_in_period=sum(not normalize_customer_ip(r.get('customer_ip')) for r in source if in_period(r)),reference_orders=len(reference),window=args.window,start_date=args.start_date,end_date=args.end_date,results=results)
    args.output.write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding='utf-8')
    for r in results:print(json.dumps({k:v for k,v in r.items() if not isinstance(v,list)},ensure_ascii=False))
if __name__=='__main__':main()
