import fiji.mcp.FijiMacroBridge;
import ij.ImageJ;

// Run in a dedicated JVM, without installing the plugin or touching an existing Fiji session.
class TestBridge {
    public static void main(String[] args) throws Exception {
        new ImageJ(ImageJ.NO_SHOW);
        new FijiMacroBridge().run(args[0]);
        System.out.println("ready");
        System.in.read();
        System.exit(0);
    }
}
