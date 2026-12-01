/**
 * The evaluation network, an efficiently updatable neural network that scores a position.
 * {@link engine.forNetwork.Network} holds the weights and computes the network's output from a
 * pair of accumulators, one for each side. {@link engine.forBoard.Board} keeps those accumulators
 * and updates them as moves are made and unmade, and
 * {@link engine.forBoard.Board#evaluateNetwork()} returns the network's score for the side to move.
 * <p>
 * The default network is read once from {@value engine.forNetwork.Network#DEFAULT_NETWORK}, as a
 * classpath resource or else as a file under the working directory, and is shared read-only by
 * every board and thread. {@code build.bat} copies that file into every program it builds. The
 * file is written by the trainer in the {@code trainer} directory of the repository, whose
 * {@code nnue.py} describes the file format and the quantised arithmetic that
 * {@link engine.forNetwork.Network} reproduces exactly.
 * <p>
 * The arithmetic in {@link engine.forNetwork.VectorArithmetic} uses the incubator module
 * {@value engine.forNetwork.VectorModule#NAME}. {@link engine.forNetwork.VectorModule} tells
 * whether that module is present and starts a program again with it when it is not.
 */
package engine.forNetwork;
