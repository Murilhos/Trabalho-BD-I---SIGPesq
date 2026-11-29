package br.ufes.sigpesq.dao;

import br.ufes.sigpesq.config.DatabaseConnection;
import br.ufes.sigpesq.model.Participante;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class ParticipanteDAO {

    /** Docentes ativos: so eles podem ser coordenadores (RN-02). */
    public List<Participante> listarDocentesAtivos() {
        String sql = "SELECT id_participante, nome FROM participante "
                   + "WHERE tipo = 'Docente' AND ativo = TRUE ORDER BY nome";
        List<Participante> lista = new ArrayList<>();
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Participante p = new Participante();
                p.setIdParticipante(rs.getInt("id_participante"));
                p.setNome(rs.getString("nome"));
                p.setTipo("Docente");
                lista.add(p);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Erro ao listar docentes", e);
        }
        return lista;
    }

    /**
     * Lista participantes filtrando por status (true = ativos, false = inativos).
     * O CPF sai mascarado (***.222.333-**) para proteger o dado pessoal (RNF-03 / LGPD).
     * Traz a maior data_saida registrada em vinculo_participacao (Opcao A - sem alterar o schema).
     */
    public List<Participante> listar(boolean apenasAtivos) {
        String sql = "SELECT pt.id_participante, pt.tipo, pt.nome, pt.cpf, pt.email_institucional, pt.ativo, "
                   + "MAX(v.data_saida) AS data_encerramento "
                   + "FROM participante pt "
                   + "LEFT JOIN vinculo_participacao v ON v.id_participante = pt.id_participante "
                   + "WHERE pt.ativo = ? "
                   + "GROUP BY pt.id_participante, pt.tipo, pt.nome, pt.cpf, pt.email_institucional, pt.ativo "
                   + "ORDER BY pt.nome";
        List<Participante> lista = new ArrayList<>();
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setBoolean(1, apenasAtivos);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Participante p = new Participante();
                    p.setIdParticipante(rs.getInt("id_participante"));
                    p.setTipo(rs.getString("tipo"));
                    p.setNome(rs.getString("nome"));
                    p.setCpf(mascararCpf(rs.getString("cpf")));
                    p.setEmailInstitucional(rs.getString("email_institucional"));
                    p.setAtivo(rs.getBoolean("ativo"));
                    Date enc = rs.getDate("data_encerramento");
                    p.setDataEncerramento(enc != null ? enc.toLocalDate() : null);
                    lista.add(p);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Erro ao listar participantes", e);
        }
        return lista;
    }

    /** Cadastra um participante (RF-03). CPF e e-mail unicos sao garantidos pelo banco (RN-09, RN-14). */
    public void inserir(Participante p) {
        String sql = "INSERT INTO participante (tipo, nome, cpf, email_institucional) VALUES (?, ?, ?, ?)";
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, p.getTipo());
            ps.setString(2, p.getNome());
            ps.setString(3, p.getCpf());
            ps.setString(4, p.getEmailInstitucional());
            ps.executeUpdate();
            try (ResultSet chave = ps.getGeneratedKeys()) {
                if (chave.next()) p.setIdParticipante(chave.getInt(1));
            }
        } catch (SQLException e) {
            String msg = e.getMessage() != null && e.getMessage().contains("email")
                    ? "RN-14: já existe um participante com esse e-mail institucional."
                    : "RN-09: já existe um participante com esse CPF.";
            throw ErrosBanco.traduzir(e, msg);
        }
        p.setCpf(mascararCpf(p.getCpf()));
    }

    /** Edita os dados cadastrais de um participante (RF-18). Mantem o CPF atual se alterarCpf for false (LGPD). */
    public void atualizar(Participante p, boolean alterarCpf) {
        String sqlCheckCoord = "SELECT COUNT(*) FROM projeto_pesquisa WHERE id_coordenador = ? AND ativo = TRUE";
        String sql = alterarCpf
            ? "UPDATE participante SET tipo = ?, nome = ?, email_institucional = ?, cpf = ? WHERE id_participante = ?"
            : "UPDATE participante SET tipo = ?, nome = ?, email_institucional = ? WHERE id_participante = ?";

        try (Connection con = DatabaseConnection.getConnection()) {
            if (!"Docente".equals(p.getTipo())) {
                try (PreparedStatement ps = con.prepareStatement(sqlCheckCoord)) {
                    ps.setInt(1, p.getIdParticipante());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getInt(1) > 0) {
                            throw new IllegalArgumentException(
                                "RN-02: Não é possível alterar o tipo pois este participante coordena um ou mais projetos.");
                        }
                    }
                }
            }
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setString(1, p.getTipo());
                ps.setString(2, p.getNome());
                ps.setString(3, p.getEmailInstitucional());
                if (alterarCpf) {
                    ps.setString(4, p.getCpf());
                    ps.setInt(5, p.getIdParticipante());
                } else {
                    ps.setInt(4, p.getIdParticipante());
                }
                if (ps.executeUpdate() == 0) {
                    throw new IllegalArgumentException("Participante não encontrado.");
                }
            }
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e, "CPF ou e-mail institucional já cadastrado para outro participante.");
        }
    }

    /**
     * Encerra o participante em uma unica TRANSACAO ACID (RF-24 / RN-20):
     * 1) Marca participante como inativo (ativo = FALSE);
     * 2) Encerra vinculos ativos dele e das equipes de projetos em andamento que ele coordena;
     * 3) Altera a situacao desses projetos em andamento para 'Cancelado'.
     * OBS: Exclusao logica (RF-24): o registro continua no banco para preservar o historico. 
     */
    public void inativar(int idParticipante, LocalDate dataEncerramento) {
        String sqlInativar = "UPDATE participante SET ativo = FALSE WHERE id_participante = ? AND ativo = TRUE";
        // Garante respeito simultaneo a RN-11 (data_saida > data_entrada) e RN-17 (data_saida <= data_termino)
        String sqlEncerrarVinculos =
            "UPDATE vinculo_participacao v "
          + "JOIN projeto_pesquisa p ON p.codigo = v.codigo_projeto "
          + "SET v.data_saida = LEAST(GREATEST(?, DATE_ADD(v.data_entrada, INTERVAL 1 DAY)), p.data_termino) "
          + "WHERE v.data_saida IS NULL "
          + "  AND (v.id_participante = ? OR (p.id_coordenador = ? AND p.situacao = 'Em andamento' AND p.ativo = TRUE))";
        String sqlCancelarProjetos =
            "UPDATE projeto_pesquisa SET situacao = 'Cancelado' "
          + "WHERE id_coordenador = ? AND situacao = 'Em andamento' AND ativo = TRUE";

        try (Connection con = DatabaseConnection.getConnection()) {
            con.setAutoCommit(false);
            try (PreparedStatement psPart = con.prepareStatement(sqlInativar);
                 PreparedStatement psVinc = con.prepareStatement(sqlEncerrarVinculos);
                 PreparedStatement psProj = con.prepareStatement(sqlCancelarProjetos)) {

                psPart.setInt(1, idParticipante);
                if (psPart.executeUpdate() == 0) {
                    throw new IllegalArgumentException("Participante não encontrado ou já encerrado.");
                }

                psVinc.setDate(1, Date.valueOf(dataEncerramento));
                psVinc.setInt(2, idParticipante);
                psVinc.setInt(3, idParticipante);
                psVinc.executeUpdate();

                psProj.setInt(1, idParticipante);
                psProj.executeUpdate();

                con.commit();
            } catch (SQLException | RuntimeException e) {
                con.rollback();
                throw e;
            } finally {
                con.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e, "Erro ao encerrar participante.");
        }
    }

    /** Reativa um participante previamente encerrado (RF-24). */
    public void reativar(int idParticipante) {
        String sql = "UPDATE participante SET ativo = TRUE WHERE id_participante = ?";
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setInt(1, idParticipante);
            if (ps.executeUpdate() == 0) throw new IllegalArgumentException("Participante não encontrado.");
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e, "Erro ao reativar participante.");
        }
    }

    static String mascararCpf(String cpf) {
        if (cpf == null || cpf.length() != 11) return cpf;
        return "***." + cpf.substring(3, 6) + "." + cpf.substring(6, 9) + "-**";
    }
}
