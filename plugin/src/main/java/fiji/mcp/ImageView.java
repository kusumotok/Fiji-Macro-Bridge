package fiji.mcp;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.measure.Calibration;
import ij.plugin.LutLoader;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;
import org.json.JSONArray;
import org.json.JSONObject;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

/** Read-only rendering: no calls that change the source image's C/Z/T, LUT, ROI or display range. */
final class ImageView {
    static final int DEFAULT_MAX_SIZE = 1568;
    static final int MAX_SIZE = 4096;
    private static final List<String> LUT_NAMES = Arrays.asList(
            "grays", "red", "green", "blue", "cyan", "magenta", "yellow", "fire", "ice", "spectrum");

    static ImagePlus select(JSONObject args) {
        if (!args.has("image")) {
            ImagePlus imp = WindowManager.getCurrentImage();
            if (imp == null) throw new IllegalArgumentException("No image is currently open");
            return imp;
        }
        Object key = args.get("image");
        if (key instanceof Number) {
            int id = ResultsPage.integer(args, "image", 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
            // WindowManager interprets positive integers as window indexes, not IDs.
            int[] ids = WindowManager.getIDList();
            if (ids != null) for (int candidate : ids) {
                if (candidate == id) {
                    ImagePlus imp = WindowManager.getImage(id);
                    if (imp != null) return imp;
                }
            }
        } else if (key instanceof String) {
            ImagePlus found = null;
            int[] ids = WindowManager.getIDList();
            if (ids != null) for (int id : ids) {
                ImagePlus imp = WindowManager.getImage(id);
                if (imp != null && imp.getTitle().equals(key)) {
                    if (found != null) throw new IllegalArgumentException("Ambiguous image title; use image ID");
                    found = imp;
                }
            }
            if (found != null) return found;
        } else throw new IllegalArgumentException("image must be an ID or exact title");
        throw new IllegalArgumentException("Image not found: " + key);
    }

    static JSONObject render(ImagePlus imp, JSONObject args) throws Exception {
        int width = imp.getWidth(), height = imp.getHeight();
        int c = imp.getC(), z = imp.getZ(), t = imp.getT();
        int slice = ResultsPage.integer(args, "slice", z, 1, imp.getNSlices());
        int frame = ResultsPage.integer(args, "frame", t, 1, imp.getNFrames());
        int max = ResultsPage.integer(args, "max_size", DEFAULT_MAX_SIZE, 1, MAX_SIZE);
        Rectangle region = new Rectangle(0, 0, width, height);
        if (args.has("region")) {
            JSONObject r = args.getJSONObject("region");
            if (!r.has("x") || !r.has("y") || !r.has("width") || !r.has("height"))
                throw new IllegalArgumentException("region requires x, y, width, height");
            int x = ResultsPage.integer(r, "x", 0, 0, width - 1);
            int y = ResultsPage.integer(r, "y", 0, 0, height - 1);
            int w = ResultsPage.integer(r, "width", width, 1, width - x);
            int h = ResultsPage.integer(r, "height", height, 1, height - y);
            region = new Rectangle(x, y, w, h);
        }
        CompositeImage composite = imp instanceof CompositeImage ? (CompositeImage)imp : null;
        String currentMode = composite == null ? "color"
                : composite.getMode() == CompositeImage.COMPOSITE ? "composite"
                : composite.getMode() == CompositeImage.GRAYSCALE ? "grayscale" : "color";
        List<Integer> channels = new ArrayList<Integer>();
        if (args.has("channels")) {
            JSONArray chosen = args.getJSONArray("channels");
            if (chosen.length() == 0) throw new IllegalArgumentException("channels cannot be empty");
            for (int i = 0; i < chosen.length(); i++) {
                int selected = ResultsPage.integer(new JSONObject().put("channel", chosen.get(i)),
                        "channel", c, 1, imp.getNChannels());
                if (channels.contains(selected)) throw new IllegalArgumentException("Duplicate channel");
                channels.add(selected);
            }
        }
        String mode = args.has("mode") ? args.getString("mode")
                : args.has("channels") ? (channels.size() > 1 ? "composite" :
                   ("grayscale".equals(currentMode) ? "grayscale" : "color")) : currentMode;
        if (!Arrays.asList("composite", "color", "grayscale").contains(mode))
            throw new IllegalArgumentException("mode must be composite, color or grayscale");
        if (channels.isEmpty()) {
            if (mode.equals("composite") && composite != null) {
                boolean[] active = composite.getActiveChannels();
                for (int i = 0; i < imp.getNChannels(); i++)
                    if (i < active.length && active[i]) channels.add(i + 1);
                if (channels.isEmpty()) channels.add(c);
            } else if (mode.equals("composite")) {
                for (int i = 1; i <= imp.getNChannels(); i++) channels.add(i);
            } else channels.add(c);
        }
        if (!mode.equals("composite") && channels.size() != 1)
            throw new IllegalArgumentException("color/grayscale mode requires exactly one channel");
        if (imp.getBitDepth() == 24 && channels.size() > 1)
            throw new IllegalArgumentException("RGB planes cannot be composited as scalar channels");

        Double min = null, maxDisplay = null;
        if (args.has("display")) {
            JSONObject d = args.getJSONObject("display");
            Object low = d.get("min"), high = d.get("max");
            if (!(low instanceof Number) || !(high instanceof Number))
                throw new IllegalArgumentException("display min/max must be numbers");
            min = ((Number)low).doubleValue(); maxDisplay = ((Number)high).doubleValue();
            if (!Double.isFinite(min) || !Double.isFinite(maxDisplay) || min >= maxDisplay)
                throw new IllegalArgumentException("display requires finite min < max");
        }
        String lut = args.has("lut") ? args.getString("lut") : null;
        if (lut != null && (!LUT_NAMES.contains(lut) || channels.size() != 1 ||
                imp.getBitDepth() == 24 || mode.equals("grayscale")))
            throw new IllegalArgumentException("lut requires a supported name, one non-RGB channel, and color/composite mode");

        boolean custom = args.has("channels") || args.has("slice") || args.has("frame")
                || args.has("mode") || args.has("display") || args.has("lut");
        BufferedImage view;
        if (!custom) {
            // ImagePlus.flatten() may render a hidden Overlay and suppress
            // the active ROI when an Overlay exists. For hidden overlays use
            // the exact active display pixels, then draw only a cloned active
            // ROI through the same annotation path as a custom view.
            if (imp.getHideOverlay()) {
                view = imp.getBufferedImage().getSubimage(region.x, region.y, region.width, region.height);
                if (imp.getRoi() != null)
                    view = annotations(imp, view, channels, slice, frame, region);
            } else {
                BufferedImage original = imp.getRoi() != null || imp.getOverlay() != null
                        ? imp.flatten().getBufferedImage() : imp.getBufferedImage();
                view = original.getSubimage(region.x, region.y, region.width, region.height);
            }
        } else {
            view = renderPlanes(imp, composite, channels, slice, frame, mode, min, maxDisplay, lut, region);
            view = annotations(imp, view, channels, slice, frame, region);
        }
        double requestedScale = Math.min(1.0, max / (double)Math.max(region.width, region.height));
        int outW = Math.max(1, (int)Math.round(region.width * requestedScale));
        int outH = Math.max(1, (int)Math.round(region.height * requestedScale));
        if (outW != region.width || outH != region.height) {
            ColorProcessor cp = new ColorProcessor(view);
            cp.setInterpolationMethod(ImageProcessor.BILINEAR);
            view = cp.resize(outW, outH, true).getBufferedImage();
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(view, "png", bytes)) throw new IllegalStateException("PNG encoder unavailable");
        JSONObject meta = new JSONObject().put("id", imp.getID()).put("title", imp.getTitle())
                .put("width", width).put("height", height).put("bit_depth", imp.getBitDepth())
                .put("type", Arrays.asList("gray8", "gray16", "gray32", "indexed8", "rgb24").get(imp.getType()))
                .put("region", new JSONObject().put("x", region.x).put("y", region.y)
                        .put("width", region.width).put("height", region.height))
                .put("output_width", outW).put("output_height", outH)
                .put("scale_x", outW/(double)region.width).put("scale_y", outH/(double)region.height);
        if (imp.getNChannels() > 1 || imp.getNSlices() > 1 || imp.getNFrames() > 1 || custom) {
            meta.put("n_channels", imp.getNChannels()).put("n_slices", imp.getNSlices()).put("n_frames", imp.getNFrames())
                    .put("channels", new JSONArray(channels)).put("slice", slice).put("frame", frame).put("mode", mode);
        }
        if (min != null) meta.put("display", new JSONObject().put("min", min).put("max", maxDisplay));
        if (lut != null) meta.put("lut", lut);
        if (imp.getRoi() != null) meta.put("has_roi", true);
        if (imp.getOverlay() != null && !imp.getHideOverlay()) meta.put("has_overlay", true);
        Calibration cal = imp.getCalibration();
        if (cal != null && cal.scaled() && Double.isFinite(cal.pixelWidth) && cal.pixelWidth > 0
                && Double.isFinite(cal.pixelHeight) && cal.pixelHeight > 0) {
            meta.put("pixel_size", new JSONObject().put("x", cal.pixelWidth).put("y", cal.pixelHeight).put("unit", cal.getUnit()));
        }
        return new JSONObject().put("png", java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()))
                .put("metadata", meta);
    }

    private static BufferedImage renderPlanes(ImagePlus imp, CompositeImage composite, List<Integer> channels,
            int z, int t, String mode, Double min, Double max, String lutName, Rectangle region) {
        BufferedImage output = new BufferedImage(region.width, region.height, BufferedImage.TYPE_INT_RGB);
        int[] pixels = new int[region.width * region.height];
        for (int channel : channels) {
            ImageProcessor ip = imp.getStack().getProcessor(imp.getStackIndex(channel, z, t)).duplicate();
            ip.resetRoi();
            if (region.x != 0 || region.y != 0 || region.width != ip.getWidth() || region.height != ip.getHeight()) {
                ip.setRoi(region);
                ip = ip.crop();
            }
            LUT sourceLut = composite == null ? ip.getLut() : composite.getChannelLut(channel);
            double lo = min != null ? min : composite == null ? imp.getDisplayRangeMin() : sourceLut.min;
            double hi = max != null ? max : composite == null ? imp.getDisplayRangeMax() : sourceLut.max;
            if (ip instanceof ColorProcessor) {
                if (min != null) ip.setMinAndMax(lo, hi);
                if (mode.equals("grayscale")) ip = ip.convertToByte(true);
            } else {
                IndexColorModel selected = sourceLut;
                if (mode.equals("grayscale")) selected = LUT.createLutFromColor(Color.WHITE);
                else if (lutName != null) selected = LutLoader.getLut(lutName);
                if (selected == null) throw new IllegalArgumentException("Selected LUT unavailable");
                ip.setColorModel(selected);
                ip.setMinAndMax(lo, hi);
            }
            // Render through ImageJ's display LUT, not TYPE_BYTE_GRAY getRGB gamma conversion.
            BufferedImage plane = new ColorProcessor(ip.createImage()).getBufferedImage();
            int[] rgb = plane.getRGB(0, 0, region.width, region.height, null, 0, region.width);
            for (int p = 0; p < rgb.length; p++) {
                int a = pixels[p], b = rgb[p];
                pixels[p] = (Math.min(255, ((a >> 16) & 255) + ((b >> 16) & 255)) << 16)
                        | (Math.min(255, ((a >> 8) & 255) + ((b >> 8) & 255)) << 8)
                        | Math.min(255, (a & 255) + (b & 255));
            }
        }
        output.setRGB(0, 0, region.width, region.height, pixels, 0, region.width);
        return output;
    }

    private static boolean matches(ImagePlus imp, Roi roi, List<Integer> channels, int z, int t) {
        if (roi.hasHyperStackPosition())
            return (roi.getCPosition() == 0 || channels.contains(roi.getCPosition()))
                    && (roi.getZPosition() == 0 || roi.getZPosition() == z)
                    && (roi.getTPosition() == 0 || roi.getTPosition() == t);
        if (roi.getPosition() == 0) return true;
        for (int channel : channels)
            if (roi.getPosition() == imp.getStackIndex(channel, z, t)) return true;
        return false;
    }

    private static BufferedImage annotations(ImagePlus source, BufferedImage view, List<Integer> channels,
            int z, int t, Rectangle region) {
        ImagePlus temporary = new ImagePlus("Bridge view", new ColorProcessor(view));
        Overlay original = source.getHideOverlay() ? null : source.getOverlay();
        Overlay overlay = original == null ? new Overlay() : original.create();
        if (original != null) for (Roi roi : original) {
            if (matches(source, roi, channels, z, t)) {
                Roi clone = (Roi)roi.clone(); clone.setPosition(0);
                overlay.add(clone);
            }
        }
        Roi active = source.getRoi();
        if (active != null && z == source.getZ() && t == source.getT() && channels.contains(source.getC())) {
            Roi clone = (Roi)active.clone(); clone.setPosition(0);
            overlay.add(clone);
        }
        if (overlay.size() == 0) return view;
        overlay.translate(-region.x, -region.y);
        temporary.setOverlay(overlay);
        return temporary.flatten().getBufferedImage();
    }
}
