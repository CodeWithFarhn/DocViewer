import re

with open('test_mad_lab.doc', 'rb') as f:
    data = f.read()

# Search for INCLUDEPICTURE in utf-16le
text_16 = data.decode('utf-16le', errors='ignore')
matches = re.findall(r'INCLUDEPICTURE\s+"([^"]+)"', text_16)
print(f"Found {len(matches)} INCLUDEPICTURE references in UTF-16LE:")
for url in matches:
    print(" -", url)

# Search in ASCII / raw bytes
matches_bytes = re.findall(rb'INCLUDEPICTURE\s+"([^"]+)"', data)
print(f"Found {len(matches_bytes)} INCLUDEPICTURE references in raw bytes:")
for url in matches_bytes:
    print(" -", url)
