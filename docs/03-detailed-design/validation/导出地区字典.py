import csv, os, sys
import win32com.client

# 把 region_code(1).xls 的所有工作表导出为一个 UTF-8 CSV（地区码补足12位）
out = sys.argv[1]
x = win32com.client.DispatchEx('Excel.Application'); x.DisplayAlerts = False
n = 0
try:
    w = x.Workbooks.Open(os.path.abspath('region_code(1).xls'), 0, True)
    with open(out, 'w', encoding='utf-8', newline='') as f:
        cw = csv.writer(f)
        for s in w.Sheets:
            for row in s.UsedRange.Value:
                if row[0] in (None, 'id'):
                    continue
                v = row[0]
                code = str(int(v)) if isinstance(v, float) else str(v)
                cw.writerow([code.zfill(12)] + [r or '' for r in row[1:6]]); n += 1
    w.Close(False)
finally:
    x.Quit()
print(n)
