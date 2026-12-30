import ij.CompositeImage;
import ij.ImagePlus;
import ij.ImageStack;
import ij.WindowManager;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.measure.ResultsTable;
import ij.process.ByteProcessor;
import ij.process.ShortProcessor;
import ij.process.FloatProcessor;
import java.util.Arrays;
import ij.process.LUT;
import java.awt.Color;

/** Deterministic synthetic data in the disposable Fiji only. */
public class ViewFixture {
    private static ImagePlus large;
    private static CompositeImage channels;

    public static String setup() {
        ResultsTable table = ResultsTable.getResultsTable();
        table.reset();
        for (int i = 0; i < 10001; i++) {
            table.incrementCounter();
            table.addValue("Measure", i + 0.234567);
            table.addValue("Mixed", i == 2 ? Double.NaN : i + 0.5);
            table.addValue("Missing", i == 0 ? Double.NaN : i == 1 ? Double.POSITIVE_INFINITY : i);
        }
        table.setValue("Mixed", 0, "hello\nworld");
        table.setLabel("first", 0);
        table.setPrecision(3);
        table.setDecimalPlaces(table.getColumnIndex("Measure"), 2);

        ByteProcessor bp = new ByteProcessor(2048, 1024);
        byte[] data = (byte[])bp.getPixels();
        for (int i = 0; i < data.length; i++) data[i] = (byte)((i % 2 == 0) ? 0 : 255);
        large = new ImagePlus("Bridge Large", bp);
        large.show();

        short[] shortPixels = new short[32*24];
        Arrays.fill(shortPixels, (short)1000);
        ImagePlus sixteen = new ImagePlus("Bridge 16", new ShortProcessor(32,24,shortPixels,null));
        sixteen.show();
        sixteen.setDisplayRange(0,2000);
        float[] floatPixels = new float[32*24];
        Arrays.fill(floatPixels, -2.0f);
        ImagePlus thirtyTwo = new ImagePlus("Bridge 32", new FloatProcessor(32,24,floatPixels));
        thirtyTwo.show();
        thirtyTwo.setDisplayRange(-10,10);

        int w = 64, h = 48;
        ImageStack stack = new ImageStack(w, h);
        for (int t = 1; t <= 2; t++) for (int z = 1; z <= 2; z++) for (int c = 1; c <= 2; c++) {
            byte[] pixels = new byte[w*h];
            byte value = (byte)(20*c + 30*z + 40*t);
            for (int p = 0; p < pixels.length; p++) pixels[p] = value;
            stack.addSlice(new ByteProcessor(w, h, pixels, null));
        }
        ImagePlus source = new ImagePlus("Bridge CZT", stack);
        source.setDimensions(2, 2, 2);
        channels = new CompositeImage(source, CompositeImage.COMPOSITE);
        channels.setChannelLut(LUT.createLutFromColor(Color.RED), 1);
        channels.setChannelLut(LUT.createLutFromColor(Color.GREEN), 2);
        channels.getCalibration().pixelWidth = 0.5;
        channels.getCalibration().pixelHeight = 0.75;
        channels.getCalibration().setUnit("um");
        channels.setPosition(1, 1, 1);
        channels.setActiveChannels("11");
        channels.show();
        channels.setPosition(1, 1, 1);
        channels.setDisplayRange(0,255);
        channels.setPosition(2, 1, 1);
        channels.setDisplayRange(0,255);
        channels.setPosition(1, 1, 1);
        Roi active = new Roi(3,4,8,9);
        active.setStrokeColor(Color.WHITE);
        channels.setRoi(active);
        Roi overlayRoi = new Roi(30,30,6,6);
        overlayRoi.setStrokeColor(Color.BLUE);
        overlayRoi.setPosition(0,2,2);
        channels.setOverlay(new Overlay(overlayRoi));
        return "" + large.getID() + "," + channels.getID();
    }

    // Adversarial table headings: a measurement named Label is not a row
    // label, and duplicate headings must retain all columns positionally.
    public static String tableCase(String kind) {
        ResultsTable table = ResultsTable.getResultsTable();
        table.reset();
        table.setPrecision(3);
        if ("empty".equals(kind)) {
            table.setHeading(0, "Label");
            return "ok";
        }
        for (int i = 0; i < 3; i++) {
            table.incrementCounter();
            table.addValue("Label", 10 + i);
            if (!"measurement".equals(kind)) {
                if (i == 0) table.addLabel("custom".equals(kind) ? "Specimen" : "Label", "r0");
                if (i == 2) table.addLabel(null, "");
                table.addValue("Specimen", 20 + i);
                table.addValue("Dup", 30 + i);
                table.addValue("SecondDup", 40 + i);
            }
        }
        table.setValue("Label", 1, "measurement");
        table.setValue("Label", 2, Double.NaN);
        if (!"measurement".equals(kind)) {
            table.setValue("Specimen", 1, "other measurement");
            table.setHeading(table.getColumnIndex("SecondDup"), "Dup");
        }
        return "ok";
    }

    // Separate hidden-overlay cases from visible ROI and overlay checks.
    public static String overlayCase(String kind) {
        channels.setPosition(1, 1, 1);
        channels.deleteRoi();
        channels.setOverlay((Overlay)null);
        if (!"visibleRoi".equals(kind)) {
            Roi outline = new Roi(30,30,6,6);
            outline.setStrokeColor(Color.BLUE);
            channels.setOverlay(new Overlay(outline));
        }
        if ("visibleRoi".equals(kind) || "hiddenWithRoi".equals(kind)) {
            Roi active = new Roi(3,4,8,9);
            active.setStrokeColor(Color.WHITE);
            channels.setRoi(active);
        }
        channels.setHideOverlay(kind.startsWith("hidden"));
        return state();
    }

    public static String state() {
        return WindowManager.getCurrentImage().getID() + ":" + channels.getC() + ":" + channels.getZ()
                + ":" + channels.getT() + ":" + channels.getDisplayRangeMin() + ":" + channels.getDisplayRangeMax()
                + ":" + (channels.getRoi() == null ? "no ROI" : channels.getRoi().getBounds())
                + ":" + (channels.getOverlay() == null ? 0 : channels.getOverlay().size())
                + ":" + channels.getHideOverlay()
                + ":" + channels.getChannelLut(1).getRGB(100) + ":" + channels.getChannelLut(2).getRGB(100)
                + ":" + channels.getStack().getProcessor(channels.getStackIndex(2,2,2)).get(0,0);
    }
}
