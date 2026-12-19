package io.github.imjustmario.radio.backend;

import java.io.File;
import paulscode.sound.codecs.CodecJOrbis;

/**
 * Decodes the oggs given as arguments with the decoder the 1.8 client uses, exiting 0 when all of
 * them finish. Runs as its own process: on a bad file the decoder loops forever, and only killing
 * the process stops it.
 */
public final class Check {

    public static void main(String[] args) throws Exception {
        for (String path : args) {
            CodecJOrbis codec = new CodecJOrbis();
            if (!codec.initialize(new File(path).toURI().toURL())) {
                System.err.println("cannot open " + path);
                System.exit(1);
            }
            while (!codec.endOfStream()) codec.read();
            codec.cleanup();
        }
        System.exit(0);
    }
}
