import unittest
from consumers.order_ip_card_identity import daily_ip_card_groups, normalize_customer_ip, customer_ip_from_order, anchored_24h_ip_card_groups


def row(i, ip, card, **kwargs):
    return dict(id=i, customer_ip=ip, card_number=card, create_time=kwargs.get('create_time','2026-10-22 12:00:00'),
                user_group=kwargs.get('user_group','A'),product_host=kwargs.get('product_host','example.test'))


class IpCardIdentityTest(unittest.TestCase):
    def test_history_before_report_start_must_participate_in_anchors(self):
        rows=[{**row(i,'192.0.2.1','411111******1111',create_time=t),'merchant_order_num':'m1'}
              for i,t in enumerate(['2026-10-20 23:00:00','2026-10-21 10:00:00','2026-10-22 01:00:00'],1)]
        groups=anchored_24h_ip_card_groups(rows,'OR')
        reported=[g[0]['id'] for g in groups if g[0]['create_time'][:10]>='2026-10-21']
        self.assertEqual([3],reported)
    def test_fixed_24h_anchor_crosses_midnight_without_extending_on_duplicates(self):
        rows=[{**row(i,'192.0.2.1','411111******1111',create_time=t),'merchant_order_num':'m1'}
              for i,t in enumerate(['2026-10-21 23:00:00','2026-10-22 00:01:00','2026-10-22 22:59:59','2026-10-22 23:00:00'],1)]
        self.assertEqual([[1,2,3],[4]], [[r['id'] for r in g] for g in anchored_24h_ip_card_groups(rows,'OR')])
    def test_same_absolute_instant_and_different_merchants(self):
        rows=[{**row(1,'192.0.2.1','411111******1111',create_time='2026-10-21T16:00:00Z'),'merchant_order_num':'m1'},
              {**row(2,'192.0.2.1','411111******1111',create_time='2026-10-22T00:00:00+08:00'),'merchant_order_num':'m1'},
              {**row(3,'192.0.2.1','411111******1111',create_time='2026-10-22 00:00:00'),'merchant_order_num':'m2'}]
        self.assertEqual([[1,2],[3]],[[r['id'] for r in g] for g in anchored_24h_ip_card_groups(rows,'AND')])
    def test_active_or_bridge_merges_without_restarting_earliest_window(self):
        rows=[{**row(i,ip,card,create_time=t),'merchant_order_num':'m1'} for i,ip,card,t in [
            (1,'192.0.2.1','411111******1111','2026-10-21 10:00:00'),
            (2,'192.0.2.2','411111******2222','2026-10-21 11:00:00'),
            (3,'192.0.2.1','411111******2222','2026-10-21 12:00:00'),
            (4,'192.0.2.2','411111******2222','2026-10-22 10:00:00')]]
        self.assertEqual([[1,2,3],[4]],[[r['id'] for r in g] for g in anchored_24h_ip_card_groups(rows,'OR')])
        self.assertEqual(3,len(anchored_24h_ip_card_groups(rows,'AND')))
    def test_merchant_scope_keeps_different_orders_separate(self):
        rows=[{**row(1,'192.0.2.1','411111******1111'),'merchant_order_num':'m1'},
              {**row(2,'192.0.2.1','411111******1111'),'merchant_order_num':'m2'},
              {**row(3,'192.0.2.1','411111******2222'),'merchant_order_num':'m1'}]
        self.assertEqual(2,len(daily_ip_card_groups(rows,'OR',within_merchant=True)))
        self.assertEqual(3,len(daily_ip_card_groups(rows,'AND',within_merchant=True)))
        self.assertEqual(1,len(daily_ip_card_groups(rows,'OR')))
    def test_missing_merchant_does_not_merge_even_with_matching_identifiers(self):
        rows=[row(1,'192.0.2.1','411111******1111'),row(2,'192.0.2.1','411111******1111')]
        self.assertEqual(2,len(daily_ip_card_groups(rows,'OR',within_merchant=True)))
    def test_or_transitively_merges_but_and_requires_both(self):
        rows=[row(1,'192.0.2.1','411111******1111'),row(2,'192.0.2.1','411111******2222'),row(3,'192.0.2.2','411111******2222')]
        self.assertEqual(1,len(daily_ip_card_groups(rows,'OR')))
        self.assertEqual(3,len(daily_ip_card_groups(rows,'AND')))
    def test_days_groups_and_optional_sites_are_separate(self):
        rows=[row(1,'192.0.2.1','411111******1111'),row(2,'192.0.2.1','411111******1111',create_time='2026-10-23'),
              row(3,'192.0.2.1','411111******1111',user_group='B'),row(4,'192.0.2.1','411111******1111',product_host='other.test')]
        self.assertEqual(4,len(daily_ip_card_groups(rows,'OR')))
        self.assertEqual(3,len(daily_ip_card_groups(rows,'OR',within_site=False)))
    def test_missing_identifiers_do_not_merge_unrelated_orders(self):
        rows=[row(1,None,None),row(2,None,None),row(3,None,'411111******1111'),row(4,None,'411111******1111')]
        self.assertEqual(3,len(daily_ip_card_groups(rows,'OR')))
        self.assertEqual(4,len(daily_ip_card_groups(rows,'AND')))
    def test_normalizes_ip_and_selects_earliest_record_without_mutating_flags(self):
        self.assertEqual('192.0.2.1',normalize_customer_ip('::ffff:192.0.2.1'))
        self.assertIsNone(customer_ip_from_order({'customer_ip':'US'}))
        self.assertEqual('2001:db8::1',normalize_customer_ip('2001:0db8::1'))
        rows=[{**row(2,'192.0.2.1','411111******1111'),'is_valid':1},{**row(1,'192.0.2.1','411111******1111'),'is_valid':0}]
        self.assertEqual(1,daily_ip_card_groups(rows,'AND')[0][0]['id'])
        self.assertEqual([1,0],[r['is_valid'] for r in rows])
