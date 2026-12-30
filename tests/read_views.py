"""MCP table/view tests on a disposable, actual Fiji process."""
import base64
import json
import struct
import zlib

from mcp import ClientSession
from mcp_client_compat import connect, is_error, mime_type, tool_list

from macro_jobs import server_params


def png_size(raw):
    assert raw.startswith(b"\x89PNG\r\n\x1a\n")
    return struct.unpack(">II", raw[16:24])


def rgb_pixel(raw, x, y):
    """Decode test-generated non-interlaced RGB8 PNG without extra dependencies."""
    w, h = png_size(raw)
    assert raw[24:26] == b"\x08\x02" and raw[28] == 0, raw[24:29]
    data = bytearray()
    pos = 8
    while pos < len(raw):
        n = struct.unpack_from(">I", raw, pos)[0]
        if raw[pos + 4:pos + 8] == b"IDAT":
            data.extend(raw[pos + 8:pos + 8 + n])
        pos += n + 12
    decoded = zlib.decompress(data)
    stride = w * 3
    previous = bytearray(stride)
    for j in range(y + 1):
        i = j * (stride + 1)
        method = decoded[i]
        row = bytearray(decoded[i + 1:i + 1 + stride])
        for k in range(stride):
            a = row[k-3] if k >= 3 else 0
            b = previous[k]
            c = previous[k-3] if k >= 3 else 0
            if method == 1:
                p = a
            elif method == 2:
                p = b
            elif method == 3:
                p = (a + b) // 2
            elif method == 4:
                v = a + b - c
                pa, pb, pc = abs(v-a), abs(v-b), abs(v-c)
                p = a if pa <= pb and pa <= pc else b if pb <= pc else c
            else:
                assert method == 0
                p = 0
            row[k] = (row[k]+p) & 255
        previous = row
    return tuple(previous[x*3:x*3+3])


async def check(port, executable=None):
    async with connect(server_params(port, executable)) as client:

        async def request(tool, **args):
            response = await client.call_tool(tool, args)
            assert not is_error(response), (tool, args, response.content)
            return response

        async def call(tool, **args):
            return json.loads((await request(tool, **args)).content[0].text)

        async def view(**args):
            response = await request("get_image_content", **args)
            assert len(response.content) == 2 and mime_type(response.content[0]) == "image/png"
            raw = base64.b64decode(response.content[0].data)
            m = json.loads(response.content[1].text)
            assert png_size(raw) == (m["output_width"], m["output_height"])
            return raw, m

        async def reject(tool, **args):
            response = await client.call_tool(tool, args)
            assert is_error(response), (tool, args, response)

        await call("run_macro", macro='run("Clear Results");')
        empty = await call("get_results")
        assert empty["rows"] == [] and empty["total"] == 0 and "next_offset" not in empty
        first = await call("run_macro", macro='return call("ViewFixture.setup");')
        large_id, czt_id = map(int, first["result"].split(","))
        page = await call("get_results")
        assert page["total"] == 10001 and len(page["rows"]) == 100 and page["next_offset"] == 100, page
        assert page["offset"] == 0
        cells = dict(zip(page["columns"], page["rows"][0]))
        assert cells == {"Label": "first", "Measure": 0.23, "Mixed": "hello\nworld", "Missing": None}, cells
        row1 = dict(zip(page["columns"], page["rows"][1]))
        assert row1["Mixed"] == 1.5 and row1["Missing"] is None and row1["Label"] is None, row1
        assert dict(zip(page["columns"], page["rows"][2]))["Mixed"] is None
        tail = await call("get_results", offset=9999, limit=100)
        assert tail["columns"] == page["columns"] and len(tail["rows"]) == 2 and "next_offset" not in tail
        assert tail["rows"][0][tail["columns"].index("Measure")] == 9999.23
        all_rows = await call("get_results", limit=10000)
        assert len(all_rows["rows"]) == 10000 and all_rows["next_offset"] == 10000
        beyond = await call("get_results", offset=2147483647)
        assert beyond["rows"] == [] and "next_offset" not in beyond
        for args in ({"offset": -1}, {"limit": 0}, {"limit": 10001}, {"offset": 0.5}):
            await reject("get_results", **args)
        print("PASS 10001-row table, paging, display precision, mixed strings/numbers and missing cells", flush=True)
        print("compact JSON bytes: 100 rows", len(json.dumps(page,ensure_ascii=False,separators=(",",":")).encode()), "10000 rows", len(json.dumps(all_rows,ensure_ascii=False,separators=(",",":")).encode()), flush=True)

        # No row labels: a regular measurement named Label retains its
        # numeric, string and missing values across page boundaries.
        await call("run_macro", macro='return call("ViewFixture.tableCase", "measurement");')
        p0 = await call("get_results", offset=0, limit=1)
        p1 = await call("get_results", offset=1, limit=2)
        assert p0["columns"] == p1["columns"] == ["Label"]
        assert p0["rows"] == [[10]] and p0["next_offset"] == 1
        assert p1["rows"] == [["measurement"], [None]] and "next_offset" not in p1

        for kind, heading in (("default", "Label"), ("custom", "Specimen")):
            await call("run_macro", macro='return call("ViewFixture.tableCase", "' + kind + '");')
            p0 = await call("get_results", offset=0, limit=2)
            p1 = await call("get_results", offset=2, limit=1)
            # Duplicate names deliberately retained, including the true row
            # label heading; values use column positions, never a dict.
            assert p0["columns"] == p1["columns"] == [heading, "Label", "Specimen", "Dup", "Dup"]
            assert p0["rows"] == [["r0", 10, 20, 30, 40],
                                     [None, "measurement", "other measurement", 31, 41]], p0
            assert p0["next_offset"] == 2
            assert p1["rows"] == [[None, None, 22, 32, 42]] and "next_offset" not in p1, p1

        await call("run_macro", macro='return call("ViewFixture.tableCase", "empty");')
        empty = await call("get_results")
        assert empty["total"] == 0 and empty["rows"] == [] and empty["columns"] == ["Label"], empty
        assert "next_offset" not in empty
        print("PASS true/custom row labels, measurement Label, duplicate headings, null cells and cross-page positions", flush=True)

        before = (await call("run_macro", macro='return call("ViewFixture.state");'))["result"]
        raw, m = await view()
        assert m["id"] == czt_id and m["width"] == 64 and m["height"] == 48 and m["has_roi"]
        assert m["pixel_size"]["x"] == 0.5 and m["pixel_size"]["y"] == 0.75
        raw, m = await view(image=large_id)
        assert m["width"] == 2048 and m["height"] == 1024 and png_size(raw) == (1568,784)
        native, m = await view(image="Bridge Large", region={"x":12,"y":14,"width":25,"height":20})
        assert png_size(native) == (25,20) and m["region"] == {"x":12,"y":14,"width":25,"height":20}
        raw, m = await view(image=large_id, max_size=4096)
        assert png_size(raw) == (2048,1024)
        raw, m = await view(image=czt_id, channels=[2], slice=2, frame=2, mode="grayscale",
                            region={"x":10,"y":10,"width":20,"height":15})
        assert m["channels"] == [2] and m["slice"] == 2 and m["frame"] == 2 and png_size(raw) == (20,15)
        gray = rgb_pixel(raw, 1, 1)
        assert all(abs(v-180) <= 1 for v in gray), gray
        raw, m = await view(image=czt_id, channels=[1,2], slice=2, frame=2, mode="composite",
                            region={"x":10,"y":10,"width":20,"height":15})
        mixed = rgb_pixel(raw, 1, 1)
        assert abs(mixed[0]-160) <= 1 and abs(mixed[1]-180) <= 1 and mixed[2] == 0, mixed
        raw, m = await view(image=czt_id, channels=[2], slice=2, frame=2, mode="color",
                            display={"min":0,"max":180}, lut="blue",
                            region={"x":10,"y":10,"width":20,"height":15})
        blue = rgb_pixel(raw, 1, 1)
        assert blue[0] == blue[1] == 0 and blue[2] >= 254, blue
        raw, m = await view(image=large_id, max_size=1024)
        assert png_size(raw) == (1024,512)
        avg = rgb_pixel(raw, 30, 30)
        assert all(120 <= v <= 135 for v in avg), avg
        raw, m = await view(image="Bridge 16", mode="grayscale", display={"min":0,"max":2000})
        assert m["type"] == "gray16" and m["bit_depth"] == 16
        assert all(abs(v-128) <= 1 for v in rgb_pixel(raw, 0, 0)), rgb_pixel(raw, 0, 0)
        raw, m = await view(image="Bridge 32", mode="grayscale", display={"min":-10,"max":10})
        assert m["type"] == "gray32" and m["bit_depth"] == 32
        assert all(abs(v-102) <= 1 for v in rgb_pixel(raw, 0, 0)), rgb_pixel(raw, 0, 0)
        for args in ({"image":999999}, {"region":{"x":63,"y":0,"width":3,"height":1}},
                     {"channels":[3]}, {"channels":[1,1]}, {"slice":3}, {"frame":3},
                     {"mode":"color","channels":[1,2]}, {"display":{"min":3,"max":1}},
                     {"lut":"../../bad"}, {"max_size":0}):
            await reject("get_image_content", **args)
        after = (await call("run_macro", macro='return call("ViewFixture.state");'))["result"]
        assert before == after, (before, after)
        # Check exact default visible/hidden overlay and ROI behavior as well
        # as the custom renderer, without altering the user's image state.
        for kind in ("visibleOverlay", "visibleRoi", "hiddenNoRoi", "hiddenWithRoi"):
            before_case = (await call("run_macro", macro='return call("ViewFixture.overlayCase", "' + kind + '");'))["result"]
            for extra in ({}, {"channels": [1, 2], "slice": 1, "frame": 1, "mode": "composite"}):
                raw, m = await view(image=czt_id, **extra)
                base_pixel = rgb_pixel(raw, 20, 20)
                overlay_pixel = rgb_pixel(raw, 33, 30)
                roi_pixel = rgb_pixel(raw, 3, 8)
                if kind == "visibleOverlay":
                    assert m.get("has_overlay") and not m.get("has_roi"), m
                    assert overlay_pixel[2] > 100, (kind, extra, overlay_pixel)
                else:
                    assert not m.get("has_overlay"), m
                    assert overlay_pixel == base_pixel, (kind, extra, overlay_pixel, base_pixel)
                if kind in ("visibleRoi", "hiddenWithRoi"):
                    assert m.get("has_roi") and roi_pixel != base_pixel, (kind, extra, roi_pixel, base_pixel)
                else:
                    assert not m.get("has_roi") and roi_pixel == base_pixel, (kind, extra, roi_pixel)
            after_case = (await call("run_macro", macro='return call("ViewFixture.state");'))["result"]
            assert before_case == after_case, (kind, before_case, after_case)
        print("PASS default/custom visible ROI, visible overlay, hidden overlay with/without ROI and source state", flush=True)
        print("PASS active/ID/title views, auto-downsampling, native ROI crop, C/Z/T color and LUT, unchanged Fiji state", flush=True)
